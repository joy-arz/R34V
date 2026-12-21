package dev.r34v.app

import org.junit.Assert.*
import org.junit.Test

class Rule34VideoTest {
    private val watch = site("video/42/title/")
    private val clip =
        """<article class="item">
        <a title="Test reel" href="/video/42/title/"><img data-rd-jpg="https://img.boomio-cdn.com/42.jpg"></a>
        <span class="duration">01:23</span><a href="/members/88/">Uploader</a><a href="/models/artist/">Artist</a>
        <a href="/videos/42/duplicate/">More</a></article>"""

    @Test
    fun parsePublicListing() {
        val listing =
            Rule34Video.parseListing(
                site(),
                clip +
                    """<a href="https://other.example/video/3/">Foreign</a><a rel=next href="/2/">Next</a>""",
            )
        assertEquals(site("latest-updates/2/"), listing.next)
        val video = listing.videos.single()
        assertEquals("Test reel", video.title)
        assertEquals("Artist", video.author)
        assertEquals(83, video.seconds)
        assertEquals("https://img.boomio-cdn.com/42.jpg", video.thumbnail)
        assertEquals(watch, video.uri)
    }

    @Test
    fun searchCursorRetainsOrderAndQuery() {
        val query = withSort(liveSearch("blue sky"), "rating")
        val page =
            Rule34Video.parseListing(
                query,
                clip +
                    """<span class="fs-pager"><a rel="prev" href="/search/blue-sky/">Prev</a><a href="/search/blue-sky/?from_videos=2" rel="next">Next ›</a></span>""",
            )
        assertEquals(site("search/blue-sky/?from_videos=2&sort_by=rating"), page.next)
        assertNull(nextListing(query, site("search/other/?from_videos=2")))
        assertNull(nextListing(query, query))
        assertNull(nextListing(query, "https://evil.example/search/blue-sky/"))
        assertNull(nextListing(query, site("login/")))
    }

    @Test
    fun finalPageAndNoResults() {
        assertNull(Rule34Video.parseListing(site(), clip).next)
        assertTrue(
            Rule34Video.parseListing(site(), """<div class="no-results">No matches</div>""")
                .videos
                .isEmpty()
        )
        assertThrows(SiteError::class.java) {
            Rule34Video.parseListing(site(), "<h1>Verification required</h1>")
        }
    }

    @Test
    fun mediaVariantsAndExplicitDownload() {
        val media =
            Rule34Video.parseVideo(
                watch,
                """<h1>Test</h1><video><source src="/test-720.mp4" label="720p"></video>
        <script>var data = {"mediaDefinitions":[{"quality":"1080","videoUrl":"https:\/\/a.boomio-cdn.com\/hd.mp4"}],
        video_alt_url: 'https://media.rule34video.com/alternate.webm',video_alt_url_text:'480p'};</script>
        <a download href="/download/42/">Download</a><video src="https://evil.example/ad.mp4"></video>""",
            )
        assertEquals(listOf(1080, 720, 480), media.streams.map { it.height })
        assertEquals(site("download/42/"), media.downloads.single().url)
        assertEquals("Test", media.title)
    }

    @Test
    fun streamIsNotAnOfflinePlaylist() {
        val hls =
            Rule34Video.parseVideo(
                watch,
                """<meta itemprop="contentUrl" content="/master.m3u8?duration=90">""",
            )
        assertEquals(1, hls.streams.size)
        assertTrue(hls.downloads.isEmpty())
        assertThrows(SiteError::class.java) {
            Rule34Video.parseVideo(watch, """<video src="http://rule34video.com/x.mp4"></video>""")
        }
    }

    @Test
    fun directPlayableFilesOnly() {
        val file =
            Rule34Video.parseVideo(
                watch,
                """<script>var cfg={video_url:'https://media.rule34video.com/a.mp4?x=1&amp;y=2'}</script>""",
            )
        assertEquals("https://media.rule34video.com/a.mp4?x=1&y=2", file.downloads.single().url)
        assertEquals(file.streams, file.downloads)
    }

    @Test
    fun slashAfterExtensionPreservesServerUrl() {
        val file = site("get_file/example/42_720p.mp4/?download=1")
        val watchInfo =
            Rule34Video.parseVideo(
                watch,
                """<script>var player={video_url:'$file',video_url_text:'720p'}</script>""",
            )
        assertEquals(file, watchInfo.streams.single().url)
        assertEquals(720, watchInfo.downloads.single().height)
    }

    @Test
    fun repeatedPlayerQualityIsPresentedOnce() {
        val result =
            Rule34Video.parseVideo(
                watch,
                """<meta itemprop="contentUrl" content="/preview_360.mp4/">
            <script>var player={video_url:'/actual_360.mp4/',video_url_text:'360p'}</script>""",
            )
        assertEquals(site("actual_360.mp4/"), result.streams.single().url)
        assertEquals(1, result.downloads.size)
    }
}
