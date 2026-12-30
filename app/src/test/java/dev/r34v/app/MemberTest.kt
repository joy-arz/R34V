package dev.r34v.app

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class MemberTest {
    private class Store : SessionStore {
        var contents = emptyList<Cookie>()

        override fun read() = contents

        override fun save(cookies: List<Cookie>) {
            contents = cookies
        }

        override fun delete() {
            contents = emptyList()
        }
    }

    @Test
    fun sessionSurvivesRestartAndSignOutIsFinal() {
        val store = Store()
        val jar = MemberCookies(store)
        val url = site().toHttpUrl()
        val cookie = Cookie.parse(url, "session=test; Path=/; Secure; HttpOnly")!!
        jar.saveFromResponse(url, listOf(cookie))
        assertTrue(store.read().isEmpty())
        jar.remember()
        val fresh = MemberCookies(store)
        assertTrue(fresh.restore())
        assertEquals(listOf(cookie), fresh.loadForRequest(site("my/").toHttpUrl()))
        for (other in
            listOf(
                "http://rule34video.com/",
                "https://cdn.rule34video.com/",
                "https://rule34video.com:8080/",
                "https://example.org/",
            )) {
            assertTrue(fresh.loadForRequest(other.toHttpUrl()).isEmpty())
        }
        fresh.forget()
        fresh.saveFromResponse(url, listOf(cookie))
        assertFalse(MemberCookies(store).restore())
    }

    @Test
    fun expiredCookiesAreDropped() {
        val url = site().toHttpUrl()
        val jar = MemberCookies()
        jar.saveFromResponse(url, listOf(Cookie.parse(url, "session=gone; Max-Age=0")!!))
        assertTrue(jar.loadForRequest(url).isEmpty())
    }

    private val login =
        """<form action="/login/"><input type="hidden" name="action" value="login">
        <input type="hidden" name="remember_me_csrf_token" value="form-value"><input name="remember_me" type="checkbox"></form>"""
    private val ok = """{"status":"success"}"""

    private fun builder(reply: (Request) -> String) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(reply(req).toResponseBody())
                .build()
        }

    private fun Request.fields(): Map<String, String> {
        val f = body as FormBody
        return (0 until f.size).associate { f.name(it) to f.value(it) }
    }

    @Test
    fun loginAndPlaylistRequestsFollowTheSiteForms() = runBlocking {
        val store = Store()
        val calls = mutableListOf<Request>()
        val client =
            MemberClient(
                builder { req ->
                    calls += req
                    when (req.url.encodedPath) {
                        "/login/" -> if (req.method == "GET") login else ok
                        "/my/" -> """<a href="/logout/">Sign out</a>"""
                        "/playlist_security.php" -> """{"csrf_token":"""" + "a".repeat(64) + "\"}"
                        "/my_playlists.php" ->
                            """{"status":"success","playlists":[{"id":42,"videos":8,"title":"Weekend"}]}"""
                        else -> ok
                    }
                },
                store,
            )
        val form = client.page(site("login/")).actionForm("login")!!
        client.access("Sign in", form, mapOf("username" to "example", "pass" to "test-only"))
        assertTrue(client.active)
        val signIn = calls[1].fields()
        assertEquals("1", signIn["remember_me"])
        assertEquals("form-value", signIn["remember_me_csrf_token"])
        assertEquals("login", signIn["action"])
        assertTrue(store.read().none { it.value == "test-only" })
        assertEquals(site("my/playlists/42/"), client.playlists().single().url)
        val url = site("video/123/sample/")
        client.mutate(url, "add_to_favourites", favoriteFields(url, "10", "42"))
        val req = calls.last()
        assertEquals("a".repeat(64), req.header("X-Playlist-CSRF"))
        assertEquals("123", req.fields()["video_id"])
        assertEquals("42", req.fields()["playlist_id"])
        assertEquals("10", req.fields()["fav_type"])
        assertEquals("POST", req.method)
        assertEquals(2, calls.count { it.method == "POST" })
        assertEquals("0", favoriteFields(url, "0")["fav_type"])
        assertEquals("1", favoriteFields(url, "1")["fav_type"])
        client.mutate(url, "vote_comment", mapOf("comment_id" to "18", "vote" to "1"))
        assertEquals("vote_comment", calls.last().fields()["action"])
        assertNull(calls.last().header("X-Playlist-CSRF"))
        for ((path, type, id) in
            listOf(
                Triple("members/8/", "user", "8"),
                Triple("models/a/", "model", "24"),
                Triple("playlists/13/example/", "playlist", "13"),
            )) {
            for (action in listOf("subscribe", "unsubscribe")) {
                val html =
                    """<button data-$action-to="$type" data-id="$id"></button>
                  <button class="hidden" data-unsubscribe-to="$type" data-id="2"></button>"""
                val op = requireNotNull(subscriptionAction(org.jsoup.Jsoup.parse(html, site(path))))
                client.mutate(site(path), op.action, mapOf(op.field to op.id))
                val call = calls.last()
                assertEquals(site(path), call.url.toString().substringBefore("?"))
                assertEquals("POST", call.method)
                assertEquals(action, call.fields()["action"])
                assertEquals(id, call.fields()[action + "_" + type + "_id"])
                assertNotNull(call.header("X-Playlist-CSRF"))
            }
        }
        assertNull(
            subscriptionAction(
                org.jsoup.Jsoup.parse(
                    """<a data-subscribe-to=user data-id=8></a>""",
                    site("members/9/"),
                )
            )
        )
    }

    @Test
    fun verifiedChangesAndMismatch() = runBlocking {
        var subscribed = false
        var favorite = false
        var ignore = false
        val client =
            MemberClient(
                builder { req ->
                    when (req.url.encodedPath) {
                        "/login/" -> if (req.method == "GET") login else ok
                        "/my/" -> """<a href="/logout/">out</a>"""
                        "/playlist_security.php" -> """{"csrf_token":"""" + "a".repeat(64) + "\"}"
                        else ->
                            if (req.method == "POST") {
                                if (!ignore)
                                    when (req.fields()["action"]) {
                                        "subscribe" -> subscribed = true
                                        "unsubscribe" -> subscribed = false
                                        "add_to_favourites" -> favorite = true
                                        "delete_from_favourites" -> favorite = false
                                    }
                                ok
                            } else if (req.url.encodedPath.startsWith("/members/"))
                                """<a data-${if(subscribed)"unsubscribe" else "subscribe"}-to=user data-id=8>Member</a>"""
                            else """<a id="${if(favorite)"delete" else "add"}_fav_0"></a>"""
                    }
                },
                Store(),
            )
        client.access(
            "Sign in",
            client.page(site("login/")).actionForm("login")!!,
            mapOf("username" to "test", "pass" to "local"),
        )
        val member = site("members/8/")
        repeat(2) {
            client.changeSubscription(member, subscriptionAction(client.page(member))!!)
            assertEquals(it == 0, subscribed)
        }
        val url = site("video/7/example/")
        assertEquals(true, client.updateSave(url, "0", false).favorite)
        assertEquals(false, client.updateSave(url, "0", true).favorite)
        ignore = true
        assertTrue(runCatching { client.updateSave(url, "0", false) }.isFailure)
        assertTrue(
            runCatching {
                    client.changeSubscription(member, subscriptionAction(client.page(member))!!)
                }
                .isFailure
        )
    }

    @Test
    fun rejectsForeignFormsAndUnconfirmedSessions() = runBlocking {
        var count = 0
        val store = Store()
        val client =
            MemberClient(
                builder {
                    count++
                    ok
                },
                store,
            )
        val forged =
            Jsoup.parse(login.replace("/login/", "https://example.org/login/"), site("login/"))
                .actionForm("login")!!
        assertTrue(runCatching { client.access("Sign in", forged, emptyMap()) }.isFailure)
        assertTrue(runCatching { client.page("https://example.org/") }.isFailure)
        assertEquals(0, count)
        val valid = Jsoup.parse(login, site("login/")).actionForm("login")!!
        assertTrue(runCatching { client.access("Sign in", valid, emptyMap()) }.isFailure)
        assertFalse(client.active)
        assertTrue(store.read().isEmpty())
        assertTrue(runCatching { client.mutate(site(), "rate") }.exceptionOrNull() is SignedOut)
        assertEquals(2, count)
    }

    @Test
    fun memberPaginationAndPublicComments() {
        val base = site("members/?view=all")
        val doc =
            Jsoup.parse(
                """<div class=cp-cr><div class=cp-cr__n><a href="/members/99/">Example</a></div>
        <div class=cp-st>3 uploads</div></div><a rel="next nofollow" href="?view=all&amp;page=2">More</a>""",
                base,
            )
        val first = parseMemberPage(doc, "Community")
        assertEquals("Example", first.links.single().title)
        assertEquals(site("members/?view=all&page=2"), first.next)
        for (link in
            listOf(
                "https://example.org/",
                "/logout/",
                "/members/?action=logout",
                "/members/?page=invalid",
            )) {
            doc.select("a[rel]").attr("href", link)
            assertNull(doc.nextMemberPage("Community"))
        }
        val video =
            Jsoup.parse(
                """<div class=list-comments><div data-comment-id=7><div class=comment-info>
        <div class=inner><a href=/members/42/>Viewer</a></div><span class=date>Today</span>
        <div class=coment-text>Test &amp; reply</div></div></div></div>""",
                site("video/10/test/"),
            )
        val comment = parseMemberPage(video, "Comments").comments.single()
        assertEquals("Test & reply", comment.text)
        assertEquals(site("members/42/"), comment.author)
    }

    @Test
    fun onlineAndDevicePlaylistsAreDistinct() {
        assertEquals("Online playlist", routeOf(site("playlists/17/test/"))?.screen)
        assertFalse("Playlist" in memberRoutes)
        assertFalse("Favourites" in memberRoutes)
        assertNull(routeOf(site("logout/")))
        assertEquals("Member favorites", routeOf(site("members/123/favourites/videos"))?.screen)
    }

    @Test
    fun memberVideoCardsAndNextPage() {
        val base = site("members/123/videos/")
        val doc =
            Jsoup.parse(
                """<div class=ma-v><a href="/video/11/test/"><img alt="Test"></a><span class=ma-v__t>Test title</span>
        <span class=ma-dur>02:31</span></div><div class=ma-pager><a href="?from_videos=2" rel="next nofollow">Next</a></div>""",
                base,
            )
        val page = parseMemberPage(doc, "Member videos")
        assertEquals(151, page.clips.single().seconds)
        assertEquals("Test title", page.clips.single().title)
        assertEquals(base + "?from_videos=2", page.next)
    }

    @Test
    fun directoriesUseOnlyApprovedPaginationRequests() {
        val artists =
            Jsoup.parse(
                """<div class="next"><a data-block-id="list_models_models_list" href="#models" data-parameters="section:;sort_by:model_viewed;from:2"></a></div>""",
                site("top-model/"),
            )
        assertTrue(artists.nextMemberPage("Top artists")!!.endsWith("from=2"))
        val chars =
            Jsoup.parse(
                """<a class="cs-more__a" href="/top-characters/?page=2">Next</a>""",
                site("top-characters/"),
            )
        assertEquals(site("top-characters/?page=2"), chars.nextMemberPage("Top characters"))
        val tags =
            Jsoup.parse("""<a data-twt-more="popular" data-twt-offset="50"></a>""", site("tags/"))
        assertEquals(tagsUrl(50), tags.nextMemberPage("Tag dictionary"))
        val json =
            org.json.JSONObject(
                """{"status":"ok","items":[{"n":"Example","url":"/tags/example/","v":5}],"total":51,"offset":50}"""
            )
        val page = directoryPage(tagsUrl(50), false, json)
        assertEquals("Example", page.links.single().title)
        assertNull(page.next)
    }

    @Test
    fun anonymousContributorsDoNotExposeProfiles() {
        val json =
            org.json.JSONObject(
                """{"status":"ok","rows":[{"rank":1,"anonymous":true,"name":"Hidden","url":"/members/34/"},{"rank":2,"name":"Example","url":"/members/28/"}]}"""
            )
        val entries = directoryPage(site("review/leaderboard/"), true, json).links
        assertEquals("Anonymous", entries.first().screen)
        assertFalse(entries.first().title.contains("Hidden"))
        assertEquals(site("members/28/"), entries.last().url)
    }

    @Test
    fun nativeUploadAndReviewUseSiteTokens() = runBlocking {
        val chunks = mutableListOf<String>()
        var token = ""
        val client =
            MemberClient(
                builder { req ->
                    when (req.url.encodedPath) {
                        "/login/" -> if (req.method == "GET") login else ok
                        "/my/" -> """<a href="/logout/">Sign out</a>"""
                        "/upload/" -> {
                            val buf = okio.Buffer()
                            req.body!!.writeTo(buf)
                            chunks += buf.readUtf8()
                            """{"status":"success","data":{"filename":"clip01"}}"""
                        }
                        "/community_review.php" ->
                            if (req.method == "GET") """{"token":"test-token"}"""
                            else {
                                token = req.header("X-Review-CSRF").orEmpty()
                                """{"status":"ok"}"""
                            }
                        else -> error("Unexpected endpoint")
                    }
                }
            )
        client.access(
            "Sign in",
            client.page(site("login/")).actionForm("login")!!,
            mapOf("username" to "sample", "pass" to "test"),
        )
        val form =
            Jsoup.parse(
                    """<form action="/upload/"><input name="action" value="upload_file"></form>""",
                    site("upload/"),
                )
                .selectFirst("form")!!
        var progress = 0f
        assertEquals("clip01", client.upload(form, "test".byteInputStream(), 4) { progress = it })
        assertEquals(1f, progress)
        assertEquals(2, chunks.size)
        assertTrue(chunks[0].contains("blob"))
        assertFalse(chunks[1].contains("blob"))
        form.attr("action", "https://example.org/")
        assertTrue(runCatching { client.upload(form, "test".byteInputStream(), 4) {} }.isFailure)
        client.review("lb_name", mapOf("value" to "0"))
        assertEquals("test-token", token)
    }
}
