package dev.r34v.app

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class FollowingTest {
    private val member = topic("Example", site("members/8/videos/"))!!
    private val artist = topic("Example", site("models/example/"))!!
    private val tag = topic("Example", site("tags/example/"))!!

    private fun clip(i: Int) =
        Clip("r34v-$i", "Video $i", "", site("video/$i/example/"), listOf("Local"))

    private fun item(i: Int) =
        """<article class=item><a href="/video/$i/example/" title="Video $i">Video $i</a></article>"""

    @Test
    fun identitiesAndTagScope() {
        assertNull(topic("Other", "https://example.org/members/8/"))
        assertNull(topic("Unsafe", site("my/subscriptions/")))
        assertEquals(site("members/8/"), member.url)
        val doc =
            Jsoup.parse(
                """<aside><a href="/tags/sidebar/">Other</a></aside>
            <div class=vp-tags><a href="/tags/example/"><span class=name>Example</span></a></div>""",
                site(),
            )
        val credits = requireNotNull(parseCredits(doc))
        assertEquals(credits, readCredits(credits.json()))
        assertEquals(1, credits.tags.size)
        val c = clip(1).credited(credits)
        assertTrue(c.matchesSource(tag))
        assertFalse(c.matchesSource(member))
        assertFalse(c.matchesSource(artist))
        assertTrue(c.terms.containsAll(listOf("Local", "Example")))
    }

    @Test
    fun relatedIsScopedAndExcludesSelf() {
        val doc =
            Jsoup.parse(
                item(3) + "<div class=js-related-filter>" + item(1) + item(2) + item(2) + "</div>",
                clip(1).uri,
            )
        assertEquals(listOf(clip(2).id), Rule34Video.relatedClips(doc).map { it.id })
    }

    @Test
    fun accountSourcesIncludeOnlySubscriptionEntries() {
        val base = site("my/subscriptions/")
        val doc =
            Jsoup.parse(
                """<main class=ma-main>
            <nav><a href="/members/5/">You</a></nav>
            <a href="/members/8/">Example</a><a href="/members/8/videos/">Videos</a>
            <a href="/models/example/">Example</a><a href="/tags/example/">Example</a>
            <a href="https://other.example/members/1/">Foreign</a>
            <a rel=next href="?from_subscriptions=2">Next</a></main>""",
                base,
            )
        val batch = followPage(FeedCursor(base), doc)
        assertEquals(listOf(member, artist, tag), batch.sources)
        assertEquals(base + "?from_subscriptions=2", batch.next)
        assertEquals(3, parseMemberPage(doc, "Subscriptions").links.size)
        val scoped =
            Jsoup.parse(
                """<div class=ma-main><a href="/members/5/">Me</a>
            <div data-rdp-sub-item data-title="Example"><a href="/members/8/"><img></a></div></div>""",
                base,
            )
        assertEquals(listOf(member), subscriptionTopics(scoped))
        val page =
            Jsoup.parse(
                item(1) +
                    """<a rel=next href="/members/9/videos/2/">Other</a>
            <a rel=next href="?from_videos=2#videos">Next</a>""",
                member.feedUrl,
            )
        assertEquals(
            member.feedUrl + "?from_videos=2",
            followPage(FeedCursor(member.feedUrl, member), page).next,
        )
        assertEquals(
            base + "2/",
            Jsoup.parse("""<a rel=next href="/my/subscriptions/2/">Next</a>""", base)
                .nextMemberPage("Subscriptions"),
        )
    }

    @Test
    fun mixesDeviceAndAccountWithoutDuplicates() = runBlocking {
        val feed = FollowingFeed()
        feed.start(listOf(artist, artist), true)
        feed.advance { c ->
            if (c.source == null) FeedBatch(emptyList(), null, listOf(artist, member))
            else FeedBatch(listOf(clip(1)), artist.url + "2/")
        }
        assertEquals(2, feed.subscriptions.size)
        feed.advance { c ->
            when (c.source) {
                member -> FeedBatch(listOf(clip(1)), null)
                artist -> FeedBatch(listOf(clip(1)), artist.url + "3/")
                else -> error("unexpected request")
            }
        }
        assertTrue(feed.pending)
        feed.advance { c ->
            assertEquals(artist.url + "3/", c.url)
            FeedBatch(listOf(clip(2)), artist.url)
        }
        assertFalse(feed.pending)
        assertEquals(listOf(clip(1), clip(2)), feed.rows.toList())
    }

    @Test
    fun retryOnlyFailedSourcesAndDiscardStaleResults() = runBlocking {
        val feed = FollowingFeed()
        feed.start(listOf(member, tag), false)
        feed.advance { c ->
            if (c.source == member) throw IOException() else FeedBatch(listOf(clip(1)), null)
        }
        assertTrue(feed.error.isNotBlank())
        assertEquals(listOf(clip(1)), feed.rows.toList())
        feed.resume()
        feed.advance { c ->
            assertEquals(member, c.source)
            FeedBatch(listOf(clip(2)), member.feedUrl + "?from_videos=2")
        }
        assertEquals("", feed.error)
        assertEquals(2, feed.rows.size)
        feed.advance {
            feed.reset(ScopeFilter.ACCOUNT)
            FeedBatch(listOf(clip(3)), null)
        }
        feed.start(listOf(member), false)
        assertFalse(feed.pending)
        assertTrue(feed.rows.isEmpty())
    }

    @Test
    fun savedQueryRoundTrip() {
        val q =
            SavedQuery(
                "example",
                SearchFilters(
                    "short",
                    "hd",
                    "week",
                    "yes",
                    listOf(FilterTag(12, "Example", "tag", true)),
                ),
                "rating",
            )
        assertEquals(q, SavedQuery.read(JSONObject(q.encode("Saved"))))
    }
}
