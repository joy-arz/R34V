package dev.r34v.app

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class DiscoveryTest {
    private val url = site("video/42/example/")
    private val html =
        """
        <aside><a href="/models/unrelated/">Sidebar</a></aside>
        <div class="vp-credits"><a class="video_meta_pill" href="/members/123/?source=discard"><img alt="icon">Publisher</a></div>
        <div class="vp-tags">
          <a class="video_meta_pill" href="/models/first/"><span class="name">First</span><small>5</small></a>
          <a class="video_meta_pill" href="/models/second/"><span class="name">Second</span></a>
          <a class="video_meta_pill" href="/models/second/">Repeated</a>
          <a class="video_meta_pill" href="https://outside.example/models/bad/">External</a>
        </div>
        <div class="comments"><a href="/members/456/">Commenter</a></div>
        <video><source src="/example-720.mp4"></video>
    """

    @Test
    fun watchAndPopupAgreeOnIdentity() {
        val actual = Rule34Video.parseVideo(url, html).credits!!
        assertEquals(listOf("First", "Second"), actual.artists.map { it.name })
        assertEquals(Credit("Publisher", site("members/123/")), actual.uploader)
        assertEquals(actual, parseCredits(Jsoup.parse(html, site("popup-video/42/"))))
        assertEquals(actual, readCredits(JSONObject(actual.json().toString())))
    }

    @Test
    fun onlyUploaderIsNeverAnArtist() {
        val credits =
            parseCredits(
                Jsoup.parse(
                    """<div class="vp-credits"><a href="/members/99/">Publisher</a></div>""",
                    url,
                )
            )!!
        assertTrue(credits.artists.isEmpty())
        assertEquals("Publisher", credits.uploader?.name)
        assertNull(
            parseCredits(Jsoup.parse("""<aside><a href="/models/other/">Other</a></aside>""", url))
        )
    }

    @Test
    fun noInventedAuthorsAndIndividualTerms() {
        val original =
            Rule34Video.parseListing(
                    site(),
                    """<article><a href="/video/42/example/" title="Test">Test</a></article>""",
                )
                .videos
                .single()
        assertTrue(original.author.isEmpty())
        assertFalse("Rule34Video" in original.terms)
        val updated = original.credited(parseCredits(Jsoup.parse(html, url)))
        assertEquals("First, Second", updated.author)
        assertTrue(updated.terms.containsAll(listOf("First", "Second", "Publisher")))
        assertEquals(updated, updated.credited(null))
        assertNull(readCredits(null))
    }

    @Test
    fun exploreCursorStaysInTimeWindow() {
        val start = withSort(site("latest-updates/"), "video_viewed_week")
        assertEquals(
            site("latest-updates/2/?sort_by=video_viewed_week"),
            nextListing(start, site("latest-updates/2/")),
        )
        assertNull(nextListing(start, site("models/other/2/")))
    }

    @Test
    fun artistCursorCannotSwitchProfiles() {
        val address = site("models/first/")
        val doc =
            Jsoup.parse(
                """<a rel="next" href="/models/other/2/">Other</a><a rel="next" href="/models/first/2/">Next</a>""",
                address,
            )
        assertEquals(site("models/first/2/"), doc.nextMemberPage("Artist"))
    }

    @Test
    fun alternateRouteCertificateIsNotHiddenByUnreachableHost() {
        val failure = java.net.NoRouteToHostException()
        failure.addSuppressed(
            javax.net.ssl.SSLHandshakeException("handshake").apply {
                initCause(java.security.cert.CertificateExpiredException("sensitive"))
            }
        )
        assertEquals("certificate", failureCode(failure))
        assertTrue(connectionError(failure).contains("certificate"))
        assertNull(readRecovery(okhttp3.Request.Builder().url(site()).build(), failure))
    }
}
