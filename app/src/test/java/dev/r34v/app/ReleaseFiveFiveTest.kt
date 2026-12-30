package dev.r34v.app

import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class ReleaseFiveFiveTest {
    private val watch = site("video/42/example/")

    @Test
    fun uploaderDatesUseTheMetadataRow() {
        val row =
            Jsoup.parse(
                """<div class="ma-v__m"><span>2.6K views</span><span>1 month ago</span><span>92%</span></div>"""
            )
        assertTrue(row.posted() > 0)
        assertTrue(row.posted() < System.currentTimeMillis())
    }

    @Test
    fun scopeAndSavedSearchSurvivePaging() {
        assertEquals(6, contentTypes.size)
        for (type in contentTypes.keys) {
            val q = SavedQuery("example", SearchFilters(type = type), "rating")
            assertEquals(q, SavedQuery.read(JSONObject(q.encode("Favorite"))))
            val url = withSort(q.filters.address(q.term), q.sort)
            val next = nextListing(url, site("search/example/?from_videos=2"))!!.toHttpUrl()
            assertEquals(type, next.queryParameter("flag1").orEmpty())
            assertEquals("rating", next.queryParameter("sort_by"))
        }
        assertEquals(site(), typedUrl(typedUrl(site(), "15"), ""))
    }

    @Test
    fun followingSortAndMatches() = runBlocking {
        val artist = topic("Name", site("models/example/"))!!
        val tag = topic("Other", site("tags/other/"))!!
        fun c(id: Int, date: Long) =
            Clip("r34v-$id", "Example", "", site("video/$id/test/"), emptyList(), published = date)
        val feed = FollowingFeed()
        feed.start(listOf(artist, tag), false)
        feed.advance { cursor ->
            if (cursor.source == artist) FeedBatch(listOf(c(1, 100), c(2, 0)), null)
            else FeedBatch(listOf(c(3, 300), c(1, 100)), null)
        }
        assertEquals(listOf("r34v-3", "r34v-1", "r34v-2"), feed.rows.map { it.id })
        assertEquals(listOf(artist, tag), feed.matches["r34v-1"])
        feed.reset()
        feed.only = artist
        feed.start(listOf(artist, tag), true)
        feed.advance {
            assertEquals(artist, it.source)
            FeedBatch(listOf(c(1, 100)), null)
        }
        assertEquals(1, feed.rows.size)
    }

    @Test
    fun dateVariants() {
        val today = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()
        assertEquals(today, publishedTime("2026-01-01T00:00:00+00:00"))
        assertEquals(today, publishedTime("2026-01-01"))
        assertEquals(today - 120000, publishedTime("Submitted: 2 minutes ago", today))
        assertEquals(0L, publishedTime("missing"))
        val doc =
            Jsoup.parse(
                """<div class="item"><a href="/video/42/example/" title="Example">Example</a><div class="added" title="Submitted: 2026-01-01">Jan</div></div>""",
                site(),
            )
        assertEquals(today, Rule34Video.parseCards(doc).values.single().published)
    }

    @Test
    fun transferIdentity() {
        val key = accountKey("account-one")
        val a = Transfer("test", 720, "work", Phase.Waiting, memberOnly = true, owner = key)
        val x = Transfer.read("test", a.encode())
        assertTrue(x.allowedFor(key))
        assertFalse(x.allowedFor(""))
        assertFalse(x.allowedFor(accountKey("another")))
        val legacy = JSONObject(a.encode()).apply { remove("owner") }
        assertFalse(Transfer.read("test", legacy.toString()).allowedFor(key))
        assertTrue(a.copy(memberOnly = false).allowedFor(""))
        assertFalse(a.encode().contains("account-one"))
    }

    @Test
    fun shareOnlyWatchPage() {
        assertEquals(watch + "#t=65", shareAddress(watch + "?session=example#old", 65200))
        assertEquals(watch, shareAddress(watch, 0))
        assertTrue(runCatching { shareAddress("https://example.org/movie.mp4", 0) }.isFailure)
    }

    @Test
    fun metadataAndScopedPages() {
        val doc =
            Jsoup.parse(
                """<article class="vp-desc">Example description</article>
        <div class="vp-credits"><a href="/categories/example/">Example</a></div>
        <div class=vp-meta><span class=item_info>42 views</span></div>
        <a href="?from_comments=2" rel=next>Comments</a>
        <div class=js-related-filter><a href="?from_related=2" rel=next>More</a></div>""",
                watch,
            )
        assertEquals("Example description", doc.details().description)
        assertEquals("42 views", doc.details().facts.single())
        assertEquals(site("categories/example/"), doc.details().categories.single().url)
        assertEquals(watch + "?from_related=2", doc.nextMemberPage("Related videos"))
        val rank =
            Jsoup.parse(
                """<a class=cs-more__a href="?page=2">More</a>""",
                site("top-characters/?by=videos&period=all"),
            )
        assertTrue(rank.nextMemberPage("Top characters")!!.contains("by=videos"))
        val cats =
            Jsoup.parse(
                """<div class=next><a data-block-id=list_categories_categories_list data-parameters="sort_by:title;from:2"></a></div>""",
                site("categories/"),
            )
        assertTrue(cats.nextMemberPage("Categories")!!.endsWith("sort_by=title&from=2"))
    }

    @Test
    fun discussionAndOwnerControls() {
        fun c(id: String, parent: String = "") = Comment(id, "Example", "", "", "", parent)
        val discussion = listOf(c("3", "1"), c("2"), c("1"), c("4", "4"))
        assertEquals(
            listOf("2", "1", "3", "4"),
            orderedComments(discussion, "Threaded").map { it.id },
        )
        assertEquals("4", orderedComments(discussion, "Newest").first().id)
        val doc =
            Jsoup.parse(
                """<div class=list-comments><div data-comment-id=1>
        <form><input name=action value=delete_comment><input name=comment_id value=1></form>
        </div><div data-comment-id=2></div></div>""",
                watch,
            )
        assertNotNull(doc.commentForm("1", "delete_comment"))
        assertNull(doc.commentForm("2", "delete_comment"))
    }

    @Test
    fun accountStateReadsOnlyVisibleControls() {
        val doc =
            Jsoup.parse(
                """<a id=delete_fav_0></a><a class=hidden id=delete_fav_1></a>
            <a id=add_fav_1></a><a id=delete_playlist_17></a>""",
                watch,
            )
        assertEquals(WebSaves(true, false, setOf("17")), doc.webSaves())
        val alternate =
            Jsoup.parse("""<a data-action="delete_from_favourites" data-fav-type="1"></a>""", watch)
        assertEquals(true, alternate.webSaves().later)
        assertNull(Jsoup.parse("", watch).webSaves().favorite)
    }
}
