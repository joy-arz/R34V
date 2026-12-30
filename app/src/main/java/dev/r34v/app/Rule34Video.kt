package dev.r34v.app

import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONTokener
import org.jsoup.Jsoup

data class Listing(val videos: List<Clip>, val next: String?)

data class Variant(
    val url: String,
    val label: String,
    val height: Int,
    val downloadOnly: Boolean = false,
)

data class VideoInfo(
    val variants: List<Variant>,
    val tags: List<String>,
    val title: String,
    val thumbnail: String = "",
    val credits: VideoCredits? = null,
    val related: List<Clip> = emptyList(),
    val details: VideoDetails = VideoDetails(),
) {
    val streams
        get() = variants.filterNot { it.downloadOnly }

    val downloads
        get() =
            variants.filter { it.downloadOnly }.ifEmpty { variants.filter { videoFile(it.url) } }
}

class SiteError(message: String) : IOException(message)

fun sourceMessage(e: Throwable) = connectionError(e)

fun siteId(url: String): String? =
    if (watchPage(url)) "r34v-" + URI(url).path.split('/')[2] else null

fun catalogUrl(url: String): Boolean =
    livePage(url) &&
        URI(url).path.let {
            it == "/" ||
                Regex(
                        """/(latest-updates|search|categories|tags|models|for-you|popular|top-rated)(/.*)?"""
                    )
                    .matches(it) ||
                Regex("""/\d+/""").matches(it)
        }

fun withSort(url: String, sort: String): String =
    if (sort.isEmpty()) url
    else url.toHttpUrl().newBuilder().setQueryParameter("sort_by", sort).build().toString()

// The homepage advertises /2/, but its canonical HTTPS listing lives under /latest-updates/.
fun nextListing(current: String, candidate: String): String? {
    if (!catalogUrl(current) || !catalogUrl(candidate)) return null
    val from = current.toHttpUrl()
    var to = candidate.toHttpUrl()
    if (to.fragment != null || from == to) return null
    if (Regex("""/\d+/""").matches(to.encodedPath))
        to = to.newBuilder().encodedPath("/latest-updates" + to.encodedPath).build()
    fun family(u: HttpUrl) =
        u.encodedPath
            .replace(Regex("""(?<!/models)(?<!/tags)(?<!/categories)(?<!/search)/\d+/?$"""), "/")
            .trimEnd('/')
            .ifEmpty { "/latest-updates" }
    if (family(from) != family(to)) return null
    for (param in searchParameters) from.queryParameter(param)?.let {
        to = to.newBuilder().setQueryParameter(param, it).build()
    }
    val sort = from.queryParameter("sort_by")
    if (sort != null) to = to.newBuilder().setQueryParameter("sort_by", sort).build()
    return to.toString().takeUnless { it == current }
}

private fun seconds(text: String): Int {
    val parts = Regex("""\b(?:\d{1,3}:)?\d{1,3}:\d{2}\b""").find(text)?.value ?: return 0
    return parts.split(':').fold(0) { total, s -> total * 60 + s.toInt() }
}

object Rule34Video {
    private val pages =
        SiteNetwork.builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()

    internal fun resetConnections() = pages.connectionPool.evictAll()

    // Every request is bound to a foreground selection or scroll. No page cache on disk.
    private suspend fun page(url: String, client: OkHttpClient): Pair<String, String> {
        val request =
            Request.Builder().url(url).header("Accept", "text/html,application/xhtml+xml").build()
        return readWithRecovery(client, request, ::fetch)
    }

    private suspend fun fetch(client: OkHttpClient, request: Request): Pair<String, String> =
        suspendCancellableCoroutine { task ->
            val url = request.url.toString()
            val call = client.newCall(request)
            task.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        task.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val result =
                                response.use { r ->
                                    if (r.isRedirect) {
                                        val target =
                                            r.header("Location")?.let(r.request.url::resolve)
                                                ?: throw SiteError("Missing redirect destination.")
                                        return@use target.toString() to ""
                                    }
                                    if (r.code in listOf(401, 403, 451))
                                        throw SiteError(
                                            "Rule34Video denied this request (HTTP " + r.code + ")."
                                        )
                                    if (r.code == 429)
                                        throw SiteError(
                                            "Request limit reached. Please try again later."
                                        )
                                    if (r.code == 404 || r.code == 410)
                                        throw SiteError(
                                            "This item was removed or is no longer available."
                                        )
                                    if (!r.isSuccessful)
                                        throw SiteError("Rule34Video returned HTTP " + r.code + ".")
                                    val input = r.body.source()
                                    if (input.request(4 * MiB + 1))
                                        throw SiteError("The page was too large to display.")
                                    url to
                                        input.readUtf8().ifBlank {
                                            throw SiteError("The site returned an empty page.")
                                        }
                                }
                            task.resume(result)
                        } catch (e: Exception) {
                            task.resumeWithException(e)
                        }
                    }
                }
            )
        }

    private suspend fun document(
        start: String,
        watch: Boolean,
        client: OkHttpClient = pages,
    ): Pair<String, String> {
        var current = start
        repeat(4) {
            if (!(if (watch) watchPage(current) else catalogUrl(current)))
                throw SiteError("Unsupported page or sign-in required.")
            val result = page(current, client)
            if (result.second.isNotEmpty()) return result
            current = result.first
        }
        throw SiteError("Too many redirects.")
    }

    internal suspend fun probe(trace: ConnectionProbe): Listing =
        withContext(Dispatchers.IO) {
            val client =
                pages
                    .newBuilder()
                    .eventListenerFactory { NetworkReport(trace) }
                    .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
                    .build()
            val (address, body) = document(site(), false, client)
            parseListing(address, body)
        }

    suspend fun list(url: String): Listing =
        withContext(Dispatchers.IO) {
            val (address, body) = document(url, false)
            parseListing(address, body)
        }

    internal suspend fun credits(url: String): VideoCredits? =
        withContext(Dispatchers.IO) {
            val id = siteId(url)?.removePrefix("r34v-") ?: return@withContext null
            val endpoint = site("popup-video/$id/")
            val (_, html) = page(endpoint, pages)
            if (html.isBlank()) return@withContext null
            val doc = Jsoup.parse(html, endpoint)
            val owner = doc.selectFirst(".vp-tags [data-video-id]")?.attr("data-video-id")
            if (!owner.isNullOrBlank() && owner != id) return@withContext null
            parseCredits(doc)
        }

    suspend fun resolve(url: String): VideoInfo =
        withContext(Dispatchers.IO) {
            val (address, body) = document(url, true)
            parseVideo(address, body)
        }

    private fun cardPoster(image: org.jsoup.nodes.Element?): String {
        if (image == null) return ""
        return listOf(
                "data-rd-src",
                "data-rd-jpg",
                "data-src",
                "data-thumb_url",
                "data-original",
                "data-webp",
                "src",
            )
            .asSequence()
            .filter { image.attr(it).isNotBlank() }
            .map(image::absUrl)
            .firstOrNull(::trustedPoster)
            .orEmpty()
    }

    internal fun watchPoster(doc: org.jsoup.nodes.Document): String {
        for ((selector, attr) in
            listOf(
                "meta[property=og:image]" to "content",
                "video[poster]" to "poster",
                "meta[name=twitter:image]" to "content",
                "link[rel=image_src]" to "href",
            )) {
            val url = doc.selectFirst(selector)?.absUrl(attr).orEmpty()
            if (trustedPoster(url)) return url
        }
        return ""
    }

    internal fun parseCards(doc: org.jsoup.nodes.Element): Map<String, Clip> {
        val clips = linkedMapOf<String, Clip>()
        for (link in doc.select("a[href]")) {
            val url = link.absUrl("href").substringBefore('#').substringBefore('?')
            val id = siteId(url) ?: continue
            val card =
                link.closest(
                    ".item,.video-item,.item-video,.videoBox,.thumb,.thumb-video,.video-card,.ma-v,article"
                ) ?: link
            val img =
                link.selectFirst("img.thumb,img[data-rd-src],img[data-rd-jpg]")
                    ?: link.selectFirst("img")
                    ?: card.selectFirst("img.thumb,img[data-rd-src],img[data-rd-jpg],img")
            val title =
                sequenceOf(
                        link.attr("title"),
                        card.selectFirst(".thumb_title,.title,.name,.ma-v__t,h3")?.text(),
                        img?.attr("alt"),
                        link.text(),
                    )
                    .filterNotNull()
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
                    ?.take(240) ?: continue
            val thumb = cardPoster(img)
            val credits = parseCredits(card, card = true)
            val duration =
                seconds(
                    card.selectFirst(".duration,.time,.marker-time,.var-duration,.ma-dur")?.text()
                        ?: card.text()
                )
            val views =
                card
                    .selectFirst(
                        ".video-views-count,.views:not(.video-comments-count),.ma-v__m > span:first-child"
                    )
                    ?.text()
                    .orEmpty()
                    .trim()
            val date =
                card
                    .selectFirst(".added,time,.date,.ma-v__m > span:nth-child(2)")
                    ?.text()
                    .orEmpty()
                    .trim()
            val rating = card.selectFirst(".rating")?.text().orEmpty().trim()
            val stats =
                listOf(
                        if (views.isNotBlank() && !views.contains("view", true)) "$views views"
                        else views,
                        rating,
                        date,
                    )
                    .filter { it.isNotBlank() && it.length < 45 }
                    .joinToString(" · ")
            val old = clips[id]
            if (old == null || old.thumbnail.isEmpty() && thumb.isNotEmpty())
                clips[id] =
                    Clip(
                        id,
                        title,
                        credits?.artistNames.orEmpty(),
                        url,
                        emptyList(),
                        seconds = duration,
                        thumbnail = thumb,
                        metadata = stats,
                        published = card.posted(),
                        credits = credits,
                    )
        }
        return clips
    }

    fun parseListing(address: String, html: String): Listing {
        require(catalogUrl(address))
        val doc = Jsoup.parse(html, address)
        return parseListing(address, doc)
    }

    internal fun parseListing(address: String, doc: org.jsoup.nodes.Document): Listing {
        require(catalogUrl(address))
        val clips = parseCards(doc)
        if (
            clips.isEmpty() &&
                doc.select(".no-results,.list-videos .empty,.empty-content").isEmpty() &&
                !Regex("""(?i)\b(no videos found|no results found|nothing found)\b""")
                    .containsMatchIn(doc.text())
        )
            throw SiteError(
                "No public video listing was found. The site may require verification or have changed."
            )
        val next =
            doc.select(
                    "a[rel*=next],link[rel*=next],.pagination .next a,.pagination a.next,.fs-pager a[href]"
                )
                .asSequence()
                .filter {
                    !it.attr("rel").equals("prev", true) &&
                        (!it.parent().let { p -> p?.hasClass("fs-pager") == true } ||
                            it.attr("rel") == "next" ||
                            it.text().contains("Next", true))
                }
                .mapNotNull { nextListing(address, it.absUrl("href")) }
                .firstOrNull()
        return Listing(clips.values.toList(), next)
    }

    private val assignment =
        Regex(
            """(?i)["']?\b(video_url|video_alt_url\d*|contentUrl|videoUrl)\b["']?\s*[:=]\s*["']([^"']{1,8192})["']"""
        )
    private val definitions = Regex("""["']?mediaDefinitions["']?\s*:\s*(?=\[)""")

    internal fun relatedClips(doc: org.jsoup.nodes.Document): List<Clip> =
        doc.select(
                ".js-related-filter,.related-videos,#related_videos,[id^=list_videos_related],.video-related"
            )
            .flatMap { parseCards(it).values }
            .filterNot { it.id == siteId(doc.location()) }
            .distinctBy { it.id }

    fun parseVideo(address: String, html: String): VideoInfo {
        require(watchPage(address))
        val doc = Jsoup.parse(html, address)
        val variants = linkedMapOf<Pair<String, Boolean>, Variant>()
        fun add(raw: String, label: String = "", download: Boolean = false) {
            if (raw.isBlank() || raw.length > 8192 || variants.size >= 40) return
            val path = raw.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
            val url = address.toHttpUrl().resolve(path)?.toString() ?: return
            if (!siteMedia(url)) return
            val filename = URI(url).path.trimEnd('/')
            val hls = filename.endsWith(".m3u8", true)
            if (
                download && hls ||
                    !videoFile(url) && !hls && !(download && filename.startsWith("/download/"))
            )
                return
            val height =
                Regex(
                        """(?<!\d)(2160|1440|1080|720|540|480|360|240)p?(?!\d)""",
                        RegexOption.IGNORE_CASE,
                    )
                    .find("$label $filename")
                    ?.groupValues
                    ?.get(1)
                    ?.toInt() ?: 0
            val caption =
                when {
                    height > 0 -> height.toString() + "p"
                    hls -> "Auto · HLS"
                    else -> "Original"
                }
            val key = url to download
            if (key !in variants || height > 0)
                variants[key] = Variant(url, caption, height, download)
        }
        for (node in
            doc.select(
                "video,video source,meta[itemprop=contentUrl],meta[property=og:video],meta[property=og:video:secure_url]"
            )) {
            for (attr in listOf("src", "data-src", "content")) add(
                node.attr(attr),
                node.attr("label") + " " + node.attr("size"),
            )
        }
        // Treat the site's inline player configuration as data. Never execute page scripts.
        for (match in definitions.findAll(html).take(3)) {
            val array =
                runCatching {
                        JSONTokener(html.substring(match.range.last + 1)).nextValue() as? JSONArray
                    }
                    .getOrNull() ?: continue
            for (i in 0 until minOf(array.length(), 35)) array.optJSONObject(i)?.let {
                add(it.optString("videoUrl"), it.optString("quality"))
            }
        }
        for (m in assignment.findAll(html).take(50)) {
            val key = m.groupValues[1]
            val label =
                Regex("""\b""" + Regex.escape(key) + """_text["']?\s*:\s*["']([^"']{1,25})""")
                    .find(html)
                    ?.groupValues
                    ?.get(1)
                    .orEmpty()
            add(m.groupValues[2], label)
        }
        for (a in doc.select("a[href]")) {
            if (
                a.hasAttr("download") ||
                    a.closest(".download,.downloads") != null ||
                    a.attr("href").startsWith("/download/") ||
                    (a.attr("title") + " " + a.text()).contains("download", true)
            )
                add(a.attr("href"), a.text() + " " + a.attr("title"), true)
        }
        if (variants.isEmpty())
            throw SiteError(
                "No supported video was found. Check your sign-in or access permissions."
            )
        val credits = parseCredits(doc)
        val tags = credits?.tags.orEmpty().map { it.name }
        // Prefer the player configuration over a duplicate metadata URL for the same rendition.
        val choices =
            variants.values
                .toList()
                .asReversed()
                .distinctBy {
                    Triple(it.downloadOnly, it.height, if (it.height == 0) it.url else "")
                }
                .sortedByDescending { it.height }
        return VideoInfo(
            choices,
            tags,
            doc.selectFirst("h1")?.text().orEmpty().take(240),
            watchPoster(doc),
            credits,
            relatedClips(doc),
            doc.details(),
        )
    }
}
