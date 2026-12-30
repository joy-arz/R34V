package dev.r34v.app

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LiveReadTest {
    @Test
    fun publicCatalogAndPagination() {
        assumeLive()
        runBlocking {
            val first = Rule34Video.list(site())
            assertTrue(first.videos.isNotEmpty())
            val second = Rule34Video.list(requireNotNull(first.next))
            assertTrue(second.videos.any { c -> first.videos.none { it.id == c.id } })
            assertTrue(Rule34Video.list(liveSearch("animation")).videos.isNotEmpty())
        }
    }

    @Test
    fun guestFormAndDictionary() {
        assumeLive()
        runBlocking {
            val client = MemberClient()
            assertNotNull(client.page(site("login/")).actionForm("login"))
            val dictionary = parseMemberPage(client.page(site("tags/")), "Tag dictionary")
            val tag = dictionary.links.first { it.url.startsWith(site("tags/")) }
            assertTrue(client.json(wikiAddress(tag.url), site("tags/")).has("entry"))
            assertFalse(client.active)
        }
    }

    @Test
    fun resetAfterLiveConnectionsOnMainThread() {
        assumeLive()
        runBlocking {
            val client = MemberClient()
            client.page(site("login/"))
            Rule34Video.list(site())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                resetSiteConnections(client)
            }
            assertNotNull(client.page(site("login/")).actionForm("login"))
        }
    }

    @Test
    fun githubStableRelease() {
        assumeLive()
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking { assertTrue(checkRelease(ctx).size > 0) }
    }

    @Test
    fun nativeConnectionReportAndPosters() {
        assumeLive()
        runBlocking {
            val probe = ConnectionProbe()
            val result = Rule34Video.probe(probe)
            val poster = result.videos.first { trustedPoster(it.thumbnail) }.thumbnail
            val head = okhttp3.Request.Builder().url(poster).head().build()
            streamClient.newCall(head).execute().use { response ->
                assertTrue(response.isSuccessful)
                assertEquals("image", response.body.contentType()?.type)
            }
            val client = MemberClient(SiteNetwork.builder(probe))
            assertNotNull(client.page(site("login/")).actionForm("login"))
            val lines = probe.take()
            assertTrue(lines.contains("FEED HTTP 200"))
            assertTrue(lines.contains("ACCESS HTTP 200"))
            assertTrue(lines.contains("stage=DONE"))
            assertTrue(lines.contains("TLSv"))
            assertFalse(lines.contains(SITE_HOST))
            assertFalse(lines.contains("/login"))
            assertFalse(lines.contains("https://"))
            assertTrue(probe.take().isEmpty())
        }
    }

    @Test
    fun exploreAndCreditLookup() {
        assumeLive()
        runBlocking {
            val first = Rule34Video.list(withSort(site("latest-updates/"), "video_viewed_week"))
            val next = requireNotNull(first.next)
            assertTrue(next.contains("sort_by=video_viewed_week"))
            val second = Rule34Video.list(next)
            assertTrue(second.videos.any { video -> first.videos.none { it.id == video.id } })
            val credits = first.videos.take(3).firstNotNullOfOrNull { Rule34Video.credits(it.uri) }
            assertNotNull(credits)
            assertTrue(credits!!.names.isNotEmpty())
            assertTrue(credits.artists.all { it.url.startsWith(site("models/")) })
            assertTrue(credits.uploader?.url?.startsWith(site("members/")) != false)
        }
    }

    @Test
    fun liveFollowSources() {
        assumeLive()
        runBlocking {
            val client = MemberClient()
            val first = Rule34Video.list(site())
            val doc =
                first.videos.take(4).firstNotNullOfOrNull { video ->
                    client.page(video.uri).takeIf {
                        val credits = parseCredits(it)
                        credits?.uploader != null &&
                            credits.artists.isNotEmpty() &&
                            credits.tags.isNotEmpty()
                    }
                } ?: error("No complete set of sources found")
            val info = requireNotNull(parseCredits(doc))
            val related = Rule34Video.relatedClips(doc)
            assertTrue(related.isNotEmpty())
            assertFalse(related.any { it.id == siteId(doc.location()) })
            val targets =
                listOf(info.artists.first(), requireNotNull(info.uploader), info.tags.first()).map {
                    requireNotNull(topic(it.name, it.url))
                }
            val feed = FollowingFeed()
            feed.start(targets, false)
            suspend fun load(cursor: FeedCursor): FeedBatch {
                val batch = followPage(cursor, client.page(cursor.url))
                assertTrue(cursor.source?.kind?.label, batch.clips.isNotEmpty())
                return batch
            }
            feed.advance(::load)
            assertTrue(feed.error.isBlank())
            val size = feed.rows.size
            assertTrue(size > 0)
            if (feed.pending) {
                feed.advance(::load)
                assertTrue(feed.error.isBlank())
                assertTrue(feed.rows.size > size)
            }
            assertEquals(feed.rows.size, feed.rows.distinctBy { it.id }.size)
            assertFalse(client.active)
        }
    }

    @Test
    fun liveDirectoriesAndFilters() {
        assumeLive()
        runBlocking {
            val client = MemberClient()
            val first = parseMemberPage(client.page(site("members/?q=blue")), "Community")
            assertTrue("Member results", first.links.isNotEmpty())
            val second = parseMemberPage(client.page(requireNotNull(first.next)), "Community")
            assertTrue(
                "More members",
                second.links.any { row -> first.links.none { it.url == row.url } },
            )
            for ((screen, url) in
                listOf(
                    "Top artists" to directoryUrl(true, "A", "model_viewed", 1),
                    "Categories" to directoryUrl(false, "", "title", 1),
                    "Top characters" to site("top-characters/?by=videos"),
                )) {
                val page = parseMemberPage(client.page(url), screen)
                assertTrue(screen, page.links.isNotEmpty())
                assertNotNull(screen, page.next)
            }
            val page = Rule34Video.list(typedUrl(site("latest-updates/"), "4747"))
            assertTrue(page.videos.isNotEmpty())
            assertTrue(page.videos.any { it.published > 0 })
            assertTrue(page.next?.contains("flag1=4747") == true)
            assertFalse(client.active)
        }
    }

    private fun assumeLive() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
        SiteNetwork.init(InstrumentationRegistry.getInstrumentation().targetContext)
    }
}
