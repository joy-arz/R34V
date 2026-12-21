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
import javax.net.ssl.SSLPeerUnverifiedException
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
    @Volatile var mode = Resolver.DEVICE
    @Volatile private var connectivity: android.net.ConnectivityManager? = null

    fun init(context: android.content.Context) {
        val app = context.applicationContext
        connectivity = app.getSystemService(android.net.ConnectivityManager::class.java)
        val prefs = app.prefs()
        mode =
            if (!prefs.getBoolean("setting:Encrypted DNS", false)) Resolver.DEVICE
            else if (prefs.getString("dnsProvider", "") == "GOOGLE") Resolver.GOOGLE
            else Resolver.CLOUDFLARE
    }

    fun transport() = transport(connectivity)

    private fun resolver(url: String) =
        DnsOverHttps.Builder()
            .client(
                OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .callTimeout(7, TimeUnit.SECONDS)
                    .build()
            )
            .url(url.toHttpUrl())
            .build()

    private val cloudflare by lazy { resolver("https://cloudflare-dns.com/dns-query") }
    private val google by lazy { resolver("https://dns.google/dns-query") }

    override fun lookup(hostname: String): List<InetAddress> {
        val dns =
            when (if (siteMedia("https://$hostname/")) mode else Resolver.DEVICE) {
                Resolver.DEVICE -> Dns.SYSTEM
                Resolver.GOOGLE -> google
                Resolver.CLOUDFLARE -> cloudflare
            }
        // Preserve resolver order, including synthesized IPv6 routes on mobile networks.
        return dns.lookup(hostname)
    }

    fun builder(probe: ConnectionProbe? = null) =
        OkHttpClient.Builder()
            .dns(this)
            .fastFallback(true)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .eventListenerFactory { NetworkReport(probe) }
}

internal fun readRecovery(request: Request, failure: IOException): RetryMode? {
    if (
        request.method != "GET" ||
            request.url.encodedPath.startsWith("/logout") ||
            !firstParty(request.url)
    )
        return null
    if (
        failure is SiteError ||
            failure is SignedOut ||
            failure is SSLPeerUnverifiedException ||
            generateSequence<Throwable>(failure) { it.cause }
                .take(8)
                .any { it is java.security.cert.CertificateException }
    )
        return null
    return when (failureCode(failure)) {
        "protocol",
        "tls-protocol",
        "handshake" -> RetryMode.HTTP1
        "dns",
        "reset",
        "refused",
        "aborted",
        "socket",
        "connect",
        "timeout",
        "no-route",
        "broken-pipe",
        "unexpected-eof",
        "network-unreachable",
        "address-unavailable" -> RetryMode.FRESH
        else -> null
    }
}

// A single fresh connection for a failed read. Never resubmit a form or retry a site denial.
internal suspend fun <T> readWithRecovery(
    client: OkHttpClient,
    request: Request,
    run: suspend (OkHttpClient, Request) -> T,
): T {
    try {
        return run(client, request)
    } catch (failure: IOException) {
        val mode = readRecovery(request, failure) ?: throw failure
        currentCoroutineContext().ensureActive()
        delay(400)
        val fresh =
            client
                .newBuilder()
                .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                .callTimeout(15, TimeUnit.SECONDS)
                .apply { if (mode == RetryMode.HTTP1) protocols(listOf(Protocol.HTTP_1_1)) }
                .build()
        return run(fresh, request.newBuilder().tag(RetryMode::class.java, mode).build())
    }
}

internal fun connectionError(e: Throwable): String {
    val causes = generateSequence(e) { it.cause }.take(6).toList()
    val code = failureCode(e)
    return when {
        e is SiteError -> e.message.orEmpty()
        code == "certificate" ->
            "Couldn’t verify the site certificate. Check the phone’s date and time, DNS settings and network."
        code == "reset" ->
            "The connection was reset. Run the connection test to see where it stopped."
        code in setOf("no-route", "network-unreachable", "address-unavailable") ->
            "No usable network route to Rule34Video. Run the connection test."
        code == "refused" -> "The connection to Rule34Video was refused."
        code == "permission" ->
            "Network access was denied. Check the app’s mobile data permissions."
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
        var dns by remember { mutableStateOf(SiteNetwork.mode) }
        var provider by remember {
            mutableStateOf(
                if (ctx.prefs().getString("dnsProvider", "") == "GOOGLE") Resolver.GOOGLE
                else Resolver.CLOUDFLARE
            )
        }
        fun switch(target: Resolver) {
            if (running || target == dns) return
            dns = target
            if (target != Resolver.DEVICE) {
                provider = target
                ctx.prefs().edit().putString("dnsProvider", target.name).apply()
            }
            v.set("Encrypted DNS", target != Resolver.DEVICE)
            SiteNetwork.mode = target
            running = true
            lines.clear()
            scope.launch {
                try {
                    resetSiteConnections(v.member)
                    v.homeFeed.reset(v.homeFeed.start, v.homeFeed.sort)
                    v.searchFeed.reset(v.searchFeed.start, v.searchFeed.sort)
                    v.resetDiscovery()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lines += "DNS" to connectionError(e)
                } finally {
                    running = false
                }
            }
        }
        SwitchRow(
            "Encrypted DNS",
            dns != Resolver.DEVICE,
            "Use the selected provider for site and media lookups. The default is your device resolver.",
        ) { on ->
            switch(if (on) provider else Resolver.DEVICE)
        }
        if (dns != Resolver.DEVICE)
            Strip {
                Pill("Cloudflare", provider == Resolver.CLOUDFLARE) { switch(Resolver.CLOUDFLARE) }
                Pill("Google", provider == Resolver.GOOGLE) { switch(Resolver.GOOGLE) }
            }
        Primary(if (running) "Checking…" else "Test connection", !running) {
            if (!running) {
                running = true
                lines.clear()
                scope.launch {
                    try {
                        val trace = ConnectionProbe()
                        val probe = MemberClient(SiteNetwork.builder(trace))
                        lines +=
                            "Network" to
                                (SiteNetwork.transport().name + " · " + SiteNetwork.mode.name)
                        suspend fun step(name: String, task: suspend () -> String) {
                            val outcome =
                                try {
                                    withContext(Dispatchers.IO) { task() }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    connectionError(e)
                                }
                            lines +=
                                name to
                                    listOf(outcome, trace.take())
                                        .filter { it.isNotEmpty() }
                                        .joinToString("\n")
                        }
                        step("DNS") {
                            try {
                                val answers = SiteNetwork.lookup(SITE_HOST)
                                Diagnostics.record(Event.LOOKUP)
                                "Resolved · " + addressFamily(answers).name
                            } catch (e: IOException) {
                                Diagnostics.record(Event.LOOKUP, e)
                                throw e
                            }
                        }
                        step("Home") {
                            val count = Rule34Video.probe(trace).videos.size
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
        if (!running && lines.isNotEmpty() && Diagnostics.running && !v.privateSession)
            Pill("Send pending diagnostics") { Diagnostics.sendNow() }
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
