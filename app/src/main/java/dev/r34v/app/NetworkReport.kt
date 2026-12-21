package dev.r34v.app

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.*
import java.net.*
import java.net.Proxy
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.*
import okhttp3.*

internal enum class Transport {
    WIFI,
    MOBILE,
    VPN,
    ETHERNET,
    OTHER,
    OFFLINE,
    UNKNOWN,
}

internal enum class PhaseOfCall {
    START,
    DNS,
    CONNECT,
    TLS,
    SEND,
    WAIT,
    BODY,
    DONE,
}

internal enum class Family {
    V4,
    V6,
    DUAL,
    UNKNOWN,
}

internal enum class Resolver {
    DEVICE,
    GOOGLE,
    CLOUDFLARE,
}

internal enum class RetryMode {
    FIRST,
    FRESH,
    HTTP1,
}

internal fun transport(manager: ConnectivityManager?): Transport {
    if (manager == null) return Transport.UNKNOWN
    return try {
        val active = manager.activeNetwork ?: return Transport.OFFLINE
        val capabilities = manager.getNetworkCapabilities(active) ?: return Transport.UNKNOWN
        when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Transport.VPN
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Transport.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Transport.MOBILE
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Transport.ETHERNET
            else -> Transport.OTHER
        }
    } catch (_: SecurityException) {
        Transport.UNKNOWN
    }
}

internal fun addressFamily(addresses: List<InetAddress>): Family {
    val v4 = addresses.any { it is Inet4Address }
    val v6 = addresses.any { it is Inet6Address }
    return when {
        v4 && v6 -> Family.DUAL
        v4 -> Family.V4
        v6 -> Family.V6
        else -> Family.UNKNOWN
    }
}

internal fun failureCode(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    // OkHttp may surface a failed route and attach the TLS failure on a different route.
    val attempts =
        causes +
            causes.flatMap { cause ->
                cause.suppressed.take(4).flatMap { other ->
                    generateSequence(other) { it.cause }.take(8).toList()
                }
            }
    // Only return a fixed code. Exception text may contain URLs and private addresses.
    fun contains(value: String) =
        causes.any { it.message?.contains(value, ignoreCase = true) == true }
    return when {
        error is SignedOut -> "sign-in-required"
        error is SiteError -> "site-response"
        attempts.any { it is SSLPeerUnverifiedException || it is CertificateException } ->
            "certificate"
        causes.any { it is UnknownHostException } -> "dns"
        causes.any { it is SecurityException } || contains("EACCES") || contains("EPERM") ->
            "permission"
        contains("ECONNRESET") || contains("connection reset") -> "reset"
        contains("ECONNREFUSED") || contains("connection refused") -> "refused"
        contains("ECONNABORTED") -> "aborted"
        contains("ENETUNREACH") || contains("network is unreachable") -> "network-unreachable"
        contains("EHOSTUNREACH") || causes.any { it is NoRouteToHostException } -> "no-route"
        contains("EADDRNOTAVAIL") -> "address-unavailable"
        contains("EPIPE") || contains("broken pipe") -> "broken-pipe"
        contains("ETIMEDOUT") || causes.any { it is SocketTimeoutException } -> "timeout"
        causes.any { it is SSLHandshakeException } -> "handshake"
        causes.any { it is SSLProtocolException } -> "tls-protocol"
        causes.any { it is SSLException } -> "tls"
        causes.any { it is ProtocolException } -> "protocol"
        causes.any { it is EOFException } -> "unexpected-eof"
        causes.any { it is InterruptedIOException } -> "timeout"
        causes.any { it is ConnectException } -> "connect"
        causes.any { it is SocketException } -> "socket"
        error is IOException -> "io"
        else -> "client"
    }
}

internal fun classifyEvent(request: Request): Event =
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
        "review",
        "community_review.php" -> Event.COMMUNITY
        "video",
        "popup-video",
        "videos" -> Event.PLAYER
        "contents" ->
            if (request.url.encodedPath.contains("videos_screenshots")) Event.ARTWORK
            else Event.NETWORK
        else -> Event.NETWORK
    }

internal class ConnectionProbe {
    private val attempts = mutableListOf<String>()

    @Synchronized
    fun add(line: String) {
        attempts.add(line)
    }

    @Synchronized fun take(): String = attempts.joinToString("\n").also { attempts.clear() }
}

// One listener per call. A connection race may try both families before choosing a route.
internal class NetworkReport(private val probe: ConnectionProbe? = null) : EventListener() {
    private var start = 0L
    private var network = Transport.UNKNOWN
    private var resolver = Resolver.DEVICE
    private var phase = PhaseOfCall.START
    private var resolved = Family.UNKNOWN
    private var localOnly = false
    private var address = Family.UNKNOWN
    private var protocol: Protocol? = null
    private var tls: TlsVersion? = null
    private var code = 0
    private var connections = 0
    private var proxy = false
    private var reused = false
    private var retry = RetryMode.FIRST
    private var event = Event.NETWORK
    private val failures = linkedSetOf<String>()
    private var collecting = false

    @Synchronized
    override fun callStart(call: Call) {
        val request = call.request()
        collecting = Diagnostics.collecting()
        if (!collecting && probe == null) return
        start = System.nanoTime()
        network = SiteNetwork.transport()
        resolver = SiteNetwork.mode
        event = classifyEvent(request)
        retry = request.tag(RetryMode::class.java) ?: RetryMode.FIRST
    }

    @Synchronized
    override fun dnsStart(call: Call, domainName: String) {
        phase = PhaseOfCall.DNS
    }

    @Synchronized
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        if (start == 0L) return
        resolved = addressFamily(inetAddressList)
        localOnly =
            inetAddressList.isNotEmpty() &&
                inetAddressList.all {
                    it.isLoopbackAddress ||
                        it.isSiteLocalAddress ||
                        it.isAnyLocalAddress ||
                        it.isLinkLocalAddress
                }
    }

    @Synchronized
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        if (start == 0L) return
        connections++
        this.proxy = proxy.type() != Proxy.Type.DIRECT
        phase = PhaseOfCall.CONNECT
        address = addressFamily(listOfNotNull(inetSocketAddress.address))
    }

    @Synchronized
    override fun secureConnectStart(call: Call) {
        phase = PhaseOfCall.TLS
    }

    @Synchronized
    override fun secureConnectEnd(call: Call, handshake: Handshake?) {
        tls = handshake?.tlsVersion
    }

    @Synchronized
    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException,
    ) {
        if (start != 0L && failures.size < 4)
            failures.add(
                addressFamily(listOfNotNull(inetSocketAddress.address)).name +
                    "/" +
                    failureCode(ioe)
            )
    }

    @Synchronized
    override fun connectionAcquired(call: Call, connection: Connection) {
        if (start == 0L) return
        reused = connections == 0
        protocol = connection.protocol()
        address = addressFamily(listOfNotNull(connection.route().socketAddress.address))
        proxy = connection.route().proxy.type() != Proxy.Type.DIRECT
        tls = connection.handshake()?.tlsVersion
        phase = PhaseOfCall.SEND
    }

    @Synchronized
    override fun requestHeadersEnd(call: Call, request: Request) {
        phase = PhaseOfCall.WAIT
    }

    @Synchronized
    override fun requestBodyStart(call: Call) {
        phase = PhaseOfCall.SEND
    }

    @Synchronized
    override fun requestBodyEnd(call: Call, byteCount: Long) {
        phase = PhaseOfCall.WAIT
    }

    @Synchronized
    override fun responseHeadersEnd(call: Call, response: Response) {
        code = response.code
        phase = PhaseOfCall.BODY
    }

    @Synchronized
    override fun callEnd(call: Call) {
        phase = PhaseOfCall.DONE
        finish(call, null)
    }

    @Synchronized
    override fun callFailed(call: Call, ioe: IOException) {
        finish(call, ioe)
    }

    private fun finish(call: Call, error: IOException?) {
        if (start == 0L || call.isCanceled() && error !is InterruptedIOException) return
        val elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        val result =
            buildList {
                    add(event.name)
                    add(
                        if (error != null) failureCode(error)
                        else if (code > 0) "HTTP $code" else "ok"
                    )
                    add(
                        when (call.request().method) {
                            "GET" -> "GET"
                            "POST" -> "POST"
                            else -> "other"
                        }
                    )
                    add(network.name)
                    add("dns=" + resolver.name)
                    if (resolved != Family.UNKNOWN) add("answers=" + resolved.name)
                    if (localOnly) add("local-only")
                    add("stage=" + phase.name)
                    if (address != Family.UNKNOWN) add(address.name)
                    if (proxy) add("proxy")
                    if (reused) add("pooled")
                    if (connections > 0) add("routes=" + connections)
                    if (failures.isNotEmpty()) add("failed=" + failures.joinToString(","))
                    tls?.let { add(it.javaName) }
                    protocol?.let { add(it.toString()) }
                    if (retry != RetryMode.FIRST) add("retry=" + retry.name)
                    add(elapsed.toString() + "ms")
                }
                .joinToString(" ")
        probe?.add(result)
        if (collecting) Diagnostics.recordNetwork(result)
    }
}
