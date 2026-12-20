package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import java.io.*
import java.net.*
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.dnsoverhttps.DnsOverHttps

internal const val AGENT = "R34V/" + BuildConfig.VERSION_NAME + " (Android)"

internal suspend fun resetSiteConnections(client: MemberClient) =
    withContext(Dispatchers.IO) {
        client.resetConnections()
        Rule34Video.resetConnections()
        streamClient.connectionPool.evictAll()
    }

internal object SiteNetwork : Dns {
    @Volatile var secureDns = false
    private val resolver by lazy {
        DnsOverHttps.Builder()
            .client(OkHttpClient.Builder().callTimeout(9, TimeUnit.SECONDS).build())
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1"))
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val dns = if (secureDns && siteMedia("https://$hostname/")) resolver else Dns.SYSTEM
        return dns.lookup(hostname).sortedBy { it !is Inet4Address }
    }

    fun builder() =
        OkHttpClient.Builder()
            .dns(this)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .protocols(listOf(Protocol.HTTP_1_1))
            .addInterceptor { chain ->
                val request = chain.request().newBuilder().header("User-Agent", AGENT).build()
                val event =
                    when (request.url.pathSegments.firstOrNull()) {
                        "login",
                        "signup",
                        "reset-password",
                        "resend-confirmation" -> Event.ACCESS
                        "my",
                        "edit-profile" -> Event.ACCOUNT
                        "",
                        "search",
                        "latest-updates",
                        "for-you" -> Event.FEED
                        "members",
                        "review" -> Event.COMMUNITY
                        else -> Event.NETWORK
                    }
                try {
                    chain.proceed(request).also { Diagnostics.record(event, http = it.code) }
                } catch (e: IOException) {
                    if (!chain.call().isCanceled()) Diagnostics.record(event, e)
                    throw e
                }
            }
}

internal fun connectionError(e: Throwable): String {
    val causes = generateSequence(e) { it.cause }.take(6).toList()
    return when {
        e is SiteError -> e.message.orEmpty()
        e is SignedOut -> "The site requires sign-in. Sign in again."
        causes.any { it is UnknownHostException } ->
            "DNS lookup failed for Rule34Video. Check Private DNS or try the encrypted DNS option."
        causes.any { it is SSLException } ->
            "The secure connection failed. Check your phone’s clock and network certificate settings."
        causes.any { it is InterruptedIOException } ->
            "Rule34Video took too long to respond. Try another network."
        causes.any { it is ConnectException || it is NoRouteToHostException } ->
            "Can’t connect to Rule34Video. Check Wi-Fi or mobile data and run the connection test."
        causes.any { it is SocketException || it is EOFException } ->
            "The connection closed before Rule34Video responded. Run the connection test."
        e is SecurityException ->
            "Android blocked network access. Check the app’s data permissions."
        else ->
            "Couldn’t read the site response (" +
                e.javaClass.simpleName +
                "). Run the connection test."
    }
}

@Composable
internal fun Connections() {
    val v = LocalLibrary.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    val lines = remember { mutableStateListOf<Pair<String, String>>() }
    MemberColumn {
        Section("Rule34Video")
        Label(
            "Check name resolution, the video feed and the sign-in form. No account details are sent.",
            15,
            Muted,
        )
        SwitchRow(
            "Encrypted DNS",
            v.enabled("Encrypted DNS"),
            "Use Cloudflare to resolve site and media hosts instead of the device resolver. Site access rules still apply.",
        ) { enabled ->
            if (!running) {
                SiteNetwork.secureDns = enabled
                v.set("Encrypted DNS", enabled)
                running = true
                lines.clear()
                scope.launch {
                    try {
                        resetSiteConnections(v.member)
                        v.homeFeed.reset(v.homeFeed.start, v.homeFeed.sort)
                        v.searchFeed.reset(v.searchFeed.start, v.searchFeed.sort)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lines += "DNS" to connectionError(e)
                    } finally {
                        running = false
                    }
                }
            }
        }
        Primary(if (running) "Checking…" else "Test connection", !running) {
            if (!running) {
                running = true
                lines.clear()
                scope.launch {
                    try {
                        val probe = MemberClient()
                        suspend fun step(name: String, task: suspend () -> String) {
                            val outcome =
                                try {
                                    withContext(Dispatchers.IO) { task() }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    connectionError(e)
                                }
                            lines += name to outcome
                        }
                        step("DNS") {
                            SiteNetwork.lookup(SITE_HOST)
                            "Resolved"
                        }
                        step("Home") {
                            val count = Rule34Video.list(site()).videos.size
                            "$count videos found"
                        }
                        step("Sign in") {
                            if (probe.page(site("login/")).actionForm("login") != null)
                                "Form available"
                            else "The site did not return a sign-in form."
                        }
                    } finally {
                        running = false
                    }
                }
            }
        }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        lines.forEach { (label, result) ->
            Label(label, 16, bold = true)
            Label(result, 15, Muted)
        }
        if (!running && lines.isNotEmpty())
            Pill("Copy results", image = icons.ContentCopy) {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(
                        android.content.ClipData.newPlainText(
                            "Connection test",
                            lines.joinToString("\n") { it.first + " — " + it.second },
                        )
                    )
            }
    }
}
