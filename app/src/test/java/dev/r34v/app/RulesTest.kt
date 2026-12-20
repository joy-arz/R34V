package dev.r34v.app

import org.junit.Assert.*
import org.junit.Test

class RulesTest {
    @Test
    fun websiteLinksAreNotMediaGrants() {
        listOf(
                "https://rule34video.com/",
                "https://media.rule34video.com./clip.mp4",
                "https://RULE34VIDEO.com/watch",
            )
            .forEach { assertEquals(LinkType.Site, linkType(it)) }
        assertEquals(LinkType.Media, linkType("https://example.com/file.mp4"))
        listOf(
                "file:///tmp/x",
                "javascript:test",
                "http://example.com",
                "https://user@host.com/video",
                "x",
            )
            .forEach { assertEquals(LinkType.Invalid, linkType(it)) }
    }

    @Test
    fun resumeOnlyAppendsMatchingRanges() {
        assertTrue(validRange("bytes 91-99/100", 91, 100))
        assertFalse(validRange("bytes 0-99/100", 91, 100))
        assertFalse(validRange("bytes 91-98/100", 91, 100))
        assertFalse(validRange("bytes 91-99/101", 91, 100))
        assertFalse(validRange(null, 0, 0))
    }

    @Test
    fun quotaBoundary() {
        assertTrue(fitsQuota(16, 16, 32))
        assertFalse(fitsQuota(17, 16, 32))
        assertFalse(fitsQuota(0, -1, 32))
        assertFalse(fitsQuota(10, Long.MAX_VALUE, 32))
    }

    @Test
    fun continuousFeed() {
        assertEquals(6, growWindow(6, 2, 25))
        assertEquals(18, growWindow(6, 4, 25))
        assertEquals(25, growWindow(18, 17, 25))
        assertEquals(25, growWindow(25, 24, 25))
        assertEquals(0, growWindow(25, 24, 0))
        assertEquals(2, growWindow(25, 24, 2))
    }

    @Test
    fun tagAndTextFiltering() {
        val words = listOf("Test Reel", "Blue", "Loop")
        assertTrue(matchesQuery(words, "+reel -night", setOf("Loop"), emptySet()))
        assertFalse(matchesQuery(words, "+reel -blue", setOf("Loop"), emptySet()))
        assertFalse(matchesQuery(words, "Test", setOf("Loop"), setOf("Loop")))
        assertFalse(matchesQuery(words, "Test", setOf("Music"), emptySet()))
    }

    @Test
    fun firstPartyNavigationOnly() {
        assertTrue(livePage(site()))
        assertTrue(livePage("https://www.rule34video.com/video/123/"))
        listOf(
                "https://rule34video.com.evil.test/",
                "https://rule34video.com@evil.test/",
                "https://evil.test@rule34video.com/",
                "http://rule34video.com/",
                "https://rule34video.com:8080/",
                "https://media.rule34video.com/file.mp4",
                "intent:open",
                "file:///private",
            )
            .forEach { assertFalse(livePage(it)) }
    }

    @Test
    fun searchIsASingleEncodedPathSegment() {
        assertEquals(site(), liveSearch("   "))
        assertEquals(site(), liveSearch(".."))
        assertEquals(
            site("search/blue-sky-%2B-%23art%2F%3F/"),
            liveSearch("  blue   sky + #art/? "),
        )
        assertEquals(site("search/%E9%9B%AA/"), liveSearch("雪"))
    }

    @Test
    fun watchAndMediaOriginsAreDistinct() {
        assertTrue(watchPage(site("video/42/slug/")))
        assertTrue(watchPage(site("videos/123")))
        assertFalse(watchPage(site("videos/favourites/")))
        assertTrue(siteMedia("https://files.rule34video.com/movie.mp4"))
        assertFalse(siteMedia("https://boomio-cdn.com.attacker.test/movie.mp4"))
        assertFalse(siteMedia("https://attacker.test@files.rule34video.com/movie.mp4"))
        assertFalse(siteMedia("https://files.rule34video.com:8443/movie.mp4"))
        assertFalse(siteMedia("https://unrelated.test/movie.mp4"))
    }

    @Test
    fun onlyVideoOffersFromLiveAreAccepted() {
        val cdn = "https://edge.boomio-cdn.com/test.MP4?token=short"
        assertTrue(downloadOffer(site(), cdn, "application/octet-stream"))
        assertTrue(downloadOffer(site(), site("file/123"), "video/webm; charset=UTF-8"))
        assertFalse(downloadOffer(site(), cdn, "text/html"))
        assertFalse(downloadOffer(site(), site("video/123/"), ""))
        assertFalse(downloadOffer("https://other.example/", cdn, "video/mp4"))
        assertFalse(downloadOffer(site(), "javascript:alert(1)", "video/mp4"))
        assertFalse(downloadOffer(site(), "http://cdn.example/clip.mp4", "video/mp4"))
        assertFalse(downloadOffer(site(), "https://cdn.example/login?next=.mp4", ""))
    }
}
