package dev.r34v.app

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.*
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class VersionFiveTest {
    @Test
    fun limitsAndPlayback() {
        for (n in listOf(1, 3, 5, -1)) assertEquals(10, quotaChoice(n))
        assertEquals(Long.MAX_VALUE, quotaBytes(0))
        assertEquals(50L * 1024 * MiB, quotaBytes(50))
        assertEquals(0L, jumpPosition(4300, 30000, false))
        assertEquals(12000L, jumpPosition(7000, 30000, true))
        assertEquals(30000L, jumpPosition(27000, 30000, true))
        assertEquals(360, sampleQuality(480))
        val variants = listOf(1080, 720, 480, 360).map { Variant("", it.toString(), it) }
        assertEquals(480, preferredVariant(variants, 480)?.height)
        assertEquals(720, preferredVariant(variants, 900)?.height)
    }

    @Test
    fun releaseChecks() {
        assertTrue(newer("v0.10.0", "0.9.9"))
        assertFalse(newer("0.5.0", "0.5.0"))
        assertFalse(newer("1.2.3-beta", "0.5.0"))
        val asset =
            JSONObject()
                .put("name", "R34V-0.6.0.apk")
                .put("state", "uploaded")
                .put("size", 8000)
                .put("digest", "sha256:" + "a".repeat(64))
                .put(
                    "browser_download_url",
                    "https://github.com/joy-arz/R34V/releases/download/v0.6.0/R34V-0.6.0.apk",
                )
        val release = JSONObject().put("tag_name", "v0.6.0").put("assets", JSONArray().put(asset))
        assertEquals("0.6.0", parseRelease(release).version)
        assertTrue(runCatching { parseRelease(release.put("prerelease", true)) }.isFailure)
        release.put("prerelease", false)
        asset.put("browser_download_url", "https://example.org/update.apk")
        assertTrue(runCatching { parseRelease(release) }.isFailure)
    }

    @Test
    fun searchSurvivesPagination() {
        val url =
            SearchFilters(
                    "10-60",
                    "1",
                    tags = listOf(FilterTag(12, "one", "tag"), FilterTag(15, "two", "cat", true)),
                )
                .address("animation")
        val page = requireNotNull(nextListing(url, site("search/animation/2/"))).toHttpUrl()
        assertEquals("all,12", page.queryParameter("tag_ids"))
        assertEquals("cat:15", page.queryParameter("temp_skip_items"))
        assertEquals("60", page.queryParameter("duration_to"))
        assertEquals("1", page.queryParameter("is_hd"))
    }

    @Test
    fun safeFormsAndDiagnostics() {
        assertEquals("dns", failureCode(java.net.UnknownHostException("private domain")))
        assertFalse(connectionError(java.io.IOException("secret")).contains("secret"))
        assertFalse(uploadLink("https://example.com/upload/"))
        assertTrue(uploadLink(site("upload-video/")))
        val doc =
            Jsoup.parse(
                """<form><input name="title" value="Sample"><input name="pass" value="never"><textarea name="description">Text</textarea><input type="checkbox" name="rules" value="1"></form>"""
            )
        assertEquals(
            mapOf("title" to "Sample", "description" to "Text"),
            fieldDefaults(doc.selectFirst("form")!!),
        )
        assertEquals("tag", wikiAddress(site("tags/example/")).toHttpUrl().queryParameter("t"))
    }

    @Test
    fun threadAndNotices() {
        val doc =
            Jsoup.parse(
                """<div class="announcement">Update</div><div class="list-comments"><div data-comment-id="4" data-parent-id="3"><div class="comment-text">Reply</div></div></div>""",
                site("video/5/"),
            )
        assertEquals(listOf("Update"), announcements(doc))
        assertEquals("3", parseMemberPage(doc, "Comments").comments.single().parent)
    }
}
