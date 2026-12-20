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

    private fun assumeLive() =
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")
}
