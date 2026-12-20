package dev.r34v.app

import java.net.URI

enum class LinkType {
    Invalid,
    Site,
    Media,
}

fun linkType(url: String): LinkType =
    runCatching {
            val uri = URI(url)
            val host = uri.host?.lowercase()?.trimEnd('.') ?: return LinkType.Invalid
            when {
                !uri.scheme.equals("https", true) || uri.userInfo != null -> LinkType.Invalid
                host == "rule34video.com" || host.endsWith(".rule34video.com") -> LinkType.Site
                else -> LinkType.Media
            }
        }
        .getOrDefault(LinkType.Invalid)

const val MiB = 1024L * 1024

fun fitsQuota(existing: Long, requested: Long, quota: Long) =
    existing >= 0 && requested >= 0 && existing <= quota && requested <= quota - existing

fun validRange(range: String?, offset: Long, length: Long): Boolean {
    val match = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range.orEmpty()) ?: return false
    val (begin, end, total) = match.destructured
    return length > 0 &&
        offset in 0 until length &&
        begin.toLongOrNull() == offset &&
        end.toLongOrNull() == length - 1 &&
        total.toLongOrNull() == length
}

fun matchesQuery(
    words: List<String>,
    query: String,
    include: Set<String>,
    exclude: Set<String>,
): Boolean {
    val text = words.joinToString(" ").lowercase()
    return words.containsAll(include) &&
        exclude.none { it in words } &&
        query.trim().lowercase().split(Regex("\\s+")).all { token ->
            if (token.startsWith("-") && token.length > 1) !text.contains(token.drop(1))
            else text.contains(token.removePrefix("+"))
        }
}

// A feed only advances when the current window is about to run out.
// Callers retain the limit and scroll anchor for each feed while watching.
fun growWindow(limit: Int, visibleIndex: Int, total: Int, step: Int = 12): Int {
    require(step > 0 && total >= 0 && limit >= 0)
    return if (visibleIndex >= limit - 2 && limit < total) minOf(limit + step, total)
    else minOf(limit, total)
}

// Allow only first-party HTTPS documents for catalog and watch requests.
const val SITE_HOST = "rule34video.com"

fun site(path: String = "") = "https://$SITE_HOST/$path"

fun livePage(url: String): Boolean =
    runCatching {
            val u = URI(url)
            u.scheme.equals("https", true) &&
                u.userInfo == null &&
                u.port in listOf(-1, 443) &&
                u.host?.lowercase() in setOf(SITE_HOST, "www.$SITE_HOST")
        }
        .getOrDefault(false)

fun liveSearch(query: String): String {
    val term = query.trim().replace(Regex("\\s+"), "-")
    if (term.isBlank() || term.all { it == '.' }) return site()
    val encoded = java.net.URLEncoder.encode(term, "UTF-8").replace("+", "%20")
    return site("search/$encoded/")
}

fun watchPage(url: String) =
    livePage(url) && Regex("/videos?/[0-9]+(?:/.*)?").matches(URI(url).rawPath)

fun siteMedia(url: String): Boolean =
    runCatching {
            val u = URI(url)
            val host = u.host?.lowercase() ?: return false
            u.scheme.equals("https", true) &&
                u.port in listOf(-1, 443) &&
                u.userInfo == null &&
                (host == SITE_HOST ||
                    host.endsWith(".$SITE_HOST") ||
                    host.endsWith(".boomio-cdn.com"))
        }
        .getOrDefault(false)

internal fun trustedPoster(url: String): Boolean {
    if (url.isBlank() || url.length > 4096 || !siteMedia(url)) return false
    val path = URI(url).path.orEmpty().lowercase()
    return path.isNotBlank() &&
        path != "/" &&
        !videoFile(url) &&
        !path.endsWith(".m3u8") &&
        path.substringAfterLast('/').substringBefore('.') !in
            setOf("blank", "placeholder", "spacer", "transparent", "loading")
}

internal fun storedPoster(url: String): String =
    if (trustedPoster(url) && URI(url).rawQuery == null) url.substringBefore('#') else ""

fun videoFile(url: String) =
    runCatching {
            linkType(url) != LinkType.Invalid &&
                URI(url).path.orEmpty().trimEnd('/').substringAfterLast('.').lowercase() in
                    setOf("mp4", "webm", "m4v", "mov", "mkv")
        }
        .getOrDefault(false)

fun downloadOffer(page: String, url: String, mime: String): Boolean {
    val type = mime.substringBefore(';').trim().lowercase()
    if (!livePage(page) || !siteMedia(url) || url.length > 8192) return false
    return type.startsWith("video/") ||
        (type in setOf("", "application/octet-stream") && videoFile(url))
}

internal fun quotaChoice(gb: Int) = if (gb in setOf(0, 10, 25, 50)) gb else 10

internal fun quotaBytes(gb: Int) = if (gb == 0) Long.MAX_VALUE else quotaChoice(gb) * 1024L * MiB

internal fun sampleQuality(q: Int) = if (q >= 720) 720 else 360

internal fun preferredVariant(options: List<Variant>, quality: Int) =
    options.filter { it.height in 1..quality }.maxByOrNull { it.height }
        ?: options.filter { it.height > 0 }.minByOrNull { it.height }
        ?: options.firstOrNull()

internal fun jumpPosition(position: Long, duration: Long, forward: Boolean) =
    (position + if (forward) 5000L else -5000L).coerceIn(
        0L,
        if (duration > 0) duration else Long.MAX_VALUE,
    )
