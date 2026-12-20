package dev.r34v.app

import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal fun firstParty(url: HttpUrl) =
    url.isHttps &&
        url.host == SITE_HOST &&
        url.port == 443 &&
        url.username.isEmpty() &&
        url.password.isEmpty()

internal class MemberCookies(private val store: SessionStore? = null) : CookieJar {
    private var persistent = false

    @Synchronized
    fun restore(): Boolean {
        val saved = store?.read().orEmpty()
        if (saved.isEmpty()) return false
        saveFromResponse(site().toHttpUrl(), saved)
        persistent = entries.isNotEmpty()
        return persistent
    }

    @Synchronized
    fun remember() {
        store?.save(entries.values.toList())
        persistent = true
    }

    @Synchronized
    fun forget() {
        persistent = false
        store?.delete()
    }

    private val entries = mutableMapOf<Pair<String, String>, Cookie>()

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!firstParty(url)) return
        cookies.filter { it.domain == SITE_HOST }.forEach { entries[it.name to it.path] = it }
        entries.values.removeAll { it.expiresAt <= System.currentTimeMillis() }
        if (persistent)
            try {
                store?.save(entries.values.toList())
            } catch (_: Exception) {
                forget()
            }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!firstParty(url)) return emptyList()
        entries.values.removeAll { it.expiresAt <= System.currentTimeMillis() }
        return entries.values.filter { it.matches(url) }.sortedByDescending { it.path.length }
    }

    @Synchronized
    fun csrf(url: HttpUrl): String {
        loadForRequest(url)
            .firstOrNull { it.name == "csrf_token" }
            ?.let {
                return it.value
            }
        val value = UUID.randomUUID().toString().replace("-", "")
        saveFromResponse(
            url,
            listOf(
                Cookie.Builder()
                    .hostOnlyDomain(SITE_HOST)
                    .secure()
                    .name("csrf_token")
                    .value(value)
                    .build()
            ),
        )
        return value
    }

    @Synchronized fun clear() = entries.clear()
}

internal val accessForms =
    mapOf(
        "Sign in" to ("login/" to "login"),
        "Create account" to ("signup/" to "signup"),
        "Reset password" to ("reset-password/" to "restore_password"),
        "Resend confirmation" to ("resend-confirmation/" to "resend_confirmation"),
    )

internal class SignedOut : IOException()

internal fun unsupported(): Nothing =
    throw SiteError("Rule34Video hasn’t made this action available here.")

internal fun Element.field(name: String) =
    selectFirst("[name=$name]")?.let { it.attr("value") }.orEmpty()

internal fun Element.hidden() =
    select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") }

internal fun Document.actionForm(vararg names: String): Element? =
    select("form").firstOrNull { it.field("action") in names }

internal fun Document.loggedIn() =
    selectFirst(
        "a[href*=/logout/],a[href$=/logout],.ma-hero__a a[href*=/edit-profile/],a[href*=/my/messages/]"
    ) != null && actionForm("login") == null

internal fun parseResult(text: String): JSONObject {
    val result =
        runCatching { JSONObject(text) }.getOrNull()
            ?: throw SiteError(
                "The site did not confirm this request. Refresh before trying again."
            )
    if (result.optString("status") != "success") {
        val error = result.optJSONArray("errors")?.optJSONObject(0)
        val code = error?.optString("code").orEmpty()
        if (code in setOf("not_logged_in", "login_required")) throw SignedOut()
        throw SiteError(
            when (error?.optString("field")) {
                "code" -> "Check the verification code and try again."
                "username",
                "pass" -> "Check your sign-in details or reset your password."
                "email" -> "Check your email address."
                "display_name" -> "Choose another display name."
                "title" -> "Choose another playlist title."
                else -> "Rule34Video declined the request. Check your details and permissions."
            }
        )
    }
    return result
}

internal class MemberClient(
    builder: OkHttpClient.Builder = OkHttpClient.Builder(),
    store: SessionStore? = null,
) {
    private val jar = MemberCookies(store)

    fun restore(): Boolean {
        active = jar.restore()
        return active
    }

    fun forget() {
        active = false
        jar.forget()
    }

    private val http =
        builder
            .cookieJar(jar)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(28, TimeUnit.SECONDS)
            .build()
    private val writes = Mutex()
    @Volatile
    var active = false
        private set

    private suspend fun execute(request: Request, limit: Long = 4 * MiB): ByteArray =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val bytes =
                                response.use { r ->
                                    val path =
                                        r.header("Location")
                                            ?.let(r.request.url::resolve)
                                            ?.encodedPath
                                    if (
                                        r.code == 401 ||
                                            path in listOf("/login/", "/login-required/") ||
                                            (path == "/" &&
                                                r.isRedirect &&
                                                r.request.url.encodedPath.startsWith("/my/"))
                                    )
                                        throw SignedOut()
                                    if (!r.isSuccessful)
                                        throw SiteError(
                                            when (r.code) {
                                                403,
                                                451 ->
                                                    "The site denied access or requires additional verification."
                                                429 -> "Too many requests. Try again later."
                                                else -> "Rule34Video returned HTTP " + r.code + "."
                                            }
                                        )
                                    val src = r.body?.source() ?: unsupported()
                                    if (src.request(limit + 1))
                                        throw SiteError("The response was too large.")
                                    src.readByteArray()
                                }
                            cont.resume(bytes)
                        } catch (e: Exception) {
                            cont.resumeWithException(e)
                        }
                    }
                }
            )
        }

    private fun request(url: String, json: Boolean = false): Request.Builder {
        val address = url.toHttpUrl()
        if (!firstParty(address)) unsupported()
        return Request.Builder()
            .url(address)
            .header("User-Agent", "R34V/0.4.0 (Android)")
            .header("Accept", if (json) "application/json" else "text/html,application/xhtml+xml")
            .header("Cache-Control", "no-store")
            .apply { if (json) header("X-Requested-With", "XMLHttpRequest") }
    }

    suspend fun page(url: String): Document =
        withContext(Dispatchers.IO) {
            val doc = Jsoup.parse(execute(request(url).build()).decodeToString(), url)
            if (
                (url.startsWith(site("my/")) || url == site("edit-profile/")) &&
                    doc.actionForm("login") != null
            )
                throw SignedOut()
            if (doc.selectFirst("title")?.text()?.contains("Just a moment", true) == true)
                throw SiteError("The site requires additional verification.")
            doc
        }

    suspend fun captcha(form: Element): ByteArray? {
        val url =
            form.selectFirst(".rda-captcha img,img[src*=/captcha/]")?.absUrl("src") ?: return null
        if (!url.startsWith(site("captcha/"))) unsupported()
        return execute(
            request(url).header("Accept", "image/*").header("Referer", form.baseUri()).build(),
            512 * 1024L,
        )
    }

    suspend fun directory(url: String, screen: String): MemberPage {
        val ranks = screen == "Tagging leaderboard"
        val period =
            url.toHttpUrl().queryParameter("period")?.takeIf { it in setOf("week", "month", "all") }
                ?: "week"
        val endpoint =
            if (ranks) site("community_review.php?action=leaderboard&period=$period&group=all")
            else url
        val referer = if (ranks) site("review/leaderboard/") else site("tags/")
        val response = execute(request(endpoint, true).header("Referer", referer).build())
        return directoryPage(url, ranks, JSONObject(response.decodeToString()))
    }

    suspend fun playlists(): List<Destination> {
        if (!active) throw SignedOut()
        val json =
            parseResult(
                execute(
                        request(site("my_playlists.php"), true)
                            .header("Referer", site("my/"))
                            .build()
                    )
                    .decodeToString()
            )
        val rows = json.optJSONArray("playlists") ?: unsupported()
        return (0 until rows.length()).mapNotNull {
            val row = rows.optJSONObject(it) ?: return@mapNotNull null
            val id = row.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
            Destination(
                row.optString("title"),
                "Online playlist",
                site("my/playlists/$id/"),
                row.optInt("videos").toString() + " videos",
            )
        }
    }

    private suspend fun post(
        url: String,
        values: Map<String, String>,
        secured: Boolean = false,
    ): JSONObject {
        val endpoint = url.toHttpUrl().newBuilder().query(null).fragment(null).build()
        val req =
            request(endpoint.toString(), true)
                .header("Origin", site().dropLast(1))
                .header("Referer", url)
        if (secured) {
            val token =
                JSONObject(
                        execute(
                                request(site("playlist_security.php"), true)
                                    .header("Referer", url)
                                    .build()
                            )
                            .decodeToString()
                    )
                    .optString("csrf_token")
            if (!Regex("[a-f0-9]{64}").matches(token))
                throw SiteError("The session could not be verified.")
            req.header("X-Playlist-CSRF", token)
        }
        val fields =
            values +
                mapOf("mode" to "async", "format" to "json", "csrf_token" to jar.csrf(endpoint))
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return parseResult(execute(req.post(body).build()).decodeToString())
    }

    suspend fun access(screen: String, form: Element, values: Map<String, String>) =
        writes.withLock {
            val (path, action) = accessForms.getValue(screen)
            val target = site(path)
            if (
                active ||
                    form.absUrl("action") != target ||
                    form.baseUri() != target ||
                    form.field("action") != action
            )
                unsupported()
            val remember =
                if (action == "login" && form.selectFirst("[name=remember_me]") != null)
                    mapOf("remember_me" to "1")
                else emptyMap()
            post(target, form.hidden() + values + remember + ("action" to action))
            if (action == "login") {
                try {
                    if (!page(site("my/")).loggedIn())
                        throw SiteError(
                            "Couldn’t confirm this session. Check your account verification."
                        )
                    try {
                        withContext(Dispatchers.IO) { jar.remember() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        throw SiteError("Couldn’t save the session securely on this device.")
                    }
                    active = true
                } finally {
                    if (!active) jar.clear()
                }
            }
        }

    suspend fun mutate(url: String, action: String, fields: Map<String, String> = emptyMap()) =
        writes.withLock {
            if (!active) throw SignedOut()
            val secured =
                action in
                    setOf(
                        "add_to_favourites",
                        "delete_from_favourites",
                        "subscribe",
                        "unsubscribe",
                        "send",
                        "send_message",
                        "send_message_complete",
                        "edit_comment",
                        "ignore_conversation",
                    )
            post(url, fields + ("action" to action), secured)
        }

    suspend fun submit(form: Element, fields: Map<String, String>) {
        val endpoint = form.absUrl("action").ifBlank { form.baseUri() }
        if (
            endpoint.substringBefore('?') != form.baseUri().substringBefore('?') ||
                form.field("action").isBlank()
        )
            unsupported()
        mutate(endpoint, form.field("action"), form.hidden() + fields)
    }

    suspend fun logout() {
        active = false
        http.dispatcher.cancelAll()
        try {
            execute(request(site("logout/")).build())
        } finally {
            jar.clear()
        }
    }
}
