package dev.r34v.app

import java.io.EOFException
import java.net.*
import javax.net.ssl.*
import kotlinx.coroutines.*
import okhttp3.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class MobileNetworkTest {
    private val request = Request.Builder().url(site("login/")).build()

    @Test
    fun socketDetailsUseFixedVocabulary() {
        assertEquals(
            "reset",
            failureCode(SocketException("read failed: ECONNRESET (Connection reset by peer)")),
        )
        assertEquals("refused", failureCode(ConnectException("ECONNREFUSED")))
        assertEquals("network-unreachable", failureCode(SocketException("ENETUNREACH")))
        assertEquals("no-route", failureCode(NoRouteToHostException()))
        assertEquals("permission", failureCode(SocketException("EPERM")))
        assertEquals("timeout", failureCode(SocketTimeoutException()))
        assertEquals("unexpected-eof", failureCode(EOFException()))
        assertEquals("certificate", failureCode(SSLPeerUnverifiedException("example")))
        assertEquals("handshake", failureCode(SSLHandshakeException("handshake failed")))
        assertEquals("socket", failureCode(SocketException("private text")))
    }

    @Test
    fun staysOnNegotiatedProtocolsAndPreservesFamilies() {
        val client = SiteNetwork.builder().build()
        assertTrue(client.fastFallback)
        assertTrue(client.protocols.containsAll(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)))
        val v4 = InetAddress.getByAddress(ByteArray(4))
        val v6 = InetAddress.getByAddress(ByteArray(16))
        assertEquals(Family.DUAL, addressFamily(listOf(v6, v4)))
        assertEquals(Family.V6, addressFamily(listOf(v6)))
        assertEquals(Family.V4, addressFamily(listOf(v4)))
    }

    @Test
    fun retriesOneReadWithFreshPool() = runBlocking {
        val source = OkHttpClient()
        var count = 0
        val result =
            readWithRecovery(source, request) { client, req ->
                if (++count == 1) throw SocketException("Connection reset by peer")
                assertNotSame(source.connectionPool, client.connectionPool)
                assertEquals(RetryMode.FRESH, req.tag(RetryMode::class.java))
                "ok"
            }
        assertEquals(2, count)
        assertEquals("ok", result)
    }

    @Test
    fun protocolFallbackIsBounded() = runBlocking {
        var calls = 0
        val error =
            runCatching {
                    readWithRecovery(OkHttpClient(), request) { client, _ ->
                        if (++calls == 2) assertEquals(listOf(Protocol.HTTP_1_1), client.protocols)
                        throw ProtocolException("bad frame")
                    }
                }
                .exceptionOrNull()
        assertTrue(error is ProtocolException)
        assertEquals(2, calls)
    }

    @Test
    fun noRepeatForSensitiveOrRejectedCalls() {
        val reset = SocketException("ECONNRESET")
        assertNull(
            readRecovery(request.newBuilder().post(FormBody.Builder().build()).build(), reset)
        )
        assertNull(readRecovery(request.newBuilder().url(site("logout/")).build(), reset))
        assertNull(
            readRecovery(request.newBuilder().url("https://elsewhere.example/").build(), reset)
        )
        assertNull(readRecovery(request, SiteError("Denied")))
        assertNull(readRecovery(request, SignedOut()))
        assertNull(readRecovery(request, SSLPeerUnverifiedException("certificate")))
        assertNull(
            readRecovery(
                request,
                SSLHandshakeException("refused").apply {
                    initCause(java.security.cert.CertificateException())
                },
            )
        )
    }

    @Test
    fun probeOmitsNetworkAndRequestIdentifiers() {
        val probe = ConnectionProbe()
        val tracker = NetworkReport(probe)
        val call =
            OkHttpClient()
                .newCall(
                    request
                        .newBuilder()
                        .url(site("search/private-text/?q=private-query"))
                        .header("Cookie", "sensitive")
                        .build()
                )
        val address = InetAddress.getByAddress(byteArrayOf(10, 2, 3, 4))
        val endpoint = InetSocketAddress(address, 443)
        tracker.callStart(call)
        tracker.dnsStart(call, SITE_HOST)
        tracker.dnsEnd(call, SITE_HOST, listOf(address))
        tracker.connectStart(call, endpoint, Proxy.NO_PROXY)
        tracker.secureConnectStart(call)
        val e = SocketException("ECONNRESET 10.2.3.4 sensitive")
        tracker.connectFailed(call, endpoint, Proxy.NO_PROXY, null, e)
        tracker.callFailed(call, e)
        val line = probe.take()
        for (value in
            listOf(
                "FEED reset",
                "stage=TLS",
                "answers=V4",
                "local-only",
                "failed=V4/reset",
            )) assertTrue(line.contains(value))
        for (value in
            listOf("private", "sensitive", SITE_HOST, "10.2.3.4", "ECONNRESET")) assertFalse(
            line.contains(value)
        )
        assertEquals("", probe.take())
    }

    @Test
    fun lazyArtworkAndWatchPosters() {
        val html =
            """<article class="thumb"><a href="/video/42/title/" title="Example"><img class="thumb rd-lz" src="data:image/gif;base64,AA==" data-rd-src="/contents/videos_screenshots/0/42/320x180/7.jpg"></a></article>"""
        val saved = Rule34Video.parseListing(site(), html).videos.single()
        assertEquals(site("contents/videos_screenshots/0/42/320x180/7.jpg"), saved.thumbnail)
        val page =
            Jsoup.parse(
                """<meta property="og:image" content="https://other.example/track.jpg"><video poster="/cover.jpg"></video>""",
                site("video/42/title/"),
            )
        assertEquals(site("cover.jpg"), Rule34Video.watchPoster(page))
        assertEquals(saved.thumbnail, storedPoster(saved.thumbnail))
        assertEquals("", storedPoster(saved.thumbnail + "?token=hidden"))
        assertFalse(trustedPoster(site("blank.gif")))
        assertFalse(trustedPoster(site("movie.mp4")))
        assertFalse(trustedPoster("https://elsewhere.example/cover.jpg"))
    }
}
