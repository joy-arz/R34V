package dev.r34v.app

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class Destination(
    val title: String,
    val screen: String,
    val url: String,
    val detail: String = "",
)

internal data class Comment(
    val id: String,
    val name: String,
    val author: String,
    val date: String,
    val text: String,
    val parent: String = "",
)

internal data class MemberPage(
    val document: Document,
    val links: List<Destination> = emptyList(),
    val comments: List<Comment> = emptyList(),
    val clips: List<Clip> = emptyList(),
    val paragraphs: List<String> = emptyList(),
    val next: String? = null,
)

internal val privateScreens =
    mapOf(
        "My profile" to "my/",
        "Edit profile" to "edit-profile/",
        "Favorites" to "my/favourites/videos/",
        "Watch later online" to "my/favourites/videos-watch-later/",
        "My playlists" to "my/playlists/",
        "Subscriptions" to "my/subscriptions/",
        "Inbox" to "my/messages/",
        "My uploads" to "my/videos/",
        "Website history" to "my/history/",
    )
internal val directories =
    mapOf(
        "Community" to "members/?view=all",
        "Top contributors" to "members/",
        "Tagging leaderboard" to "review/leaderboard/",
        "Public playlists" to "playlists/",
        "Top artists" to "top-model/",
        "Top characters" to "top-characters/",
        "Tag dictionary" to "tags/",
        "Categories" to "categories/",
        "Terms & privacy" to "terms/",
        "Copyright help" to "dmca/",
        "Compare tags" to "tags/compare/",
    )
internal val videoLists =
    setOf(
        "Member videos",
        "Member favorites",
        "Favorites",
        "Watch later online",
        "My uploads",
        "Website history",
        "Online playlist",
    )
internal val memberRoutes =
    privateScreens.keys +
        directories.keys +
        accessForms.keys +
        videoLists +
        setOf(
            "Account",
            "Member",
            "Member playlists",
            "Conversation",
            "Comments",
            "Account saves",
            "Report video",
            "Related videos",
            "Tag details",
            "Artist",
            "Category",
            "Character",
            "Upload video",
            "Edit upload",
            "Activity",
            "Tag review",
            "Announcements",
        )
internal val privateRoutes =
    privateScreens.keys +
        setOf(
            "Activity",
            "Tag review",
            "Announcements",
            "Upload video",
            "Edit upload",
            "Account saves",
            "Conversation",
            "Report video",
        )

internal fun routeOf(url: String): Page? {
    val u = url.toHttpUrlOrNull()?.takeIf(::firstParty) ?: return null
    val path = u.encodedPath.trim('/')
    val route =
        when {
            path == "login-required" -> "Account"
            path == "review/leaderboard" -> "Tagging leaderboard"
            path.matches(Regex("members/[0-9]+")) -> "Member"
            path.matches(Regex("members/[0-9]+/videos")) -> "Member videos"
            path.matches(Regex("members/[0-9]+/favourites/videos")) -> "Member favorites"
            path.matches(Regex("members/[0-9]+/playlists")) -> "Member playlists"
            path.matches(Regex("(my/)?playlists/[0-9]+(/[^/]+)?")) -> "Online playlist"
            path.matches(Regex("my/messages/[0-9]+")) -> "Conversation"
            else ->
                (accessForms.mapValues { it.value.first } + privateScreens + directories)
                    .entries
                    .firstOrNull { it.value.substringBefore('?').trim('/') == path }
                    ?.key ?: return null
        }
    return if (
        route in
            setOf(
                "Member",
                "Member videos",
                "Member favorites",
                "Member playlists",
                "Online playlist",
                "Conversation",
            )
    )
        Page(route, u.newBuilder().query(null).fragment(null).build().toString())
    else Page(route)
}

internal fun Element.caption(css: String) = selectFirst(css)?.text().orEmpty().trim()

internal fun Document.nextMemberPage(screen: String): String? {
    val base = location().toHttpUrl()
    if (screen == "Tag dictionary") {
        val offset = selectFirst("[data-twt-more=popular]")?.attr("data-twt-offset")?.toIntOrNull()
        if (offset != null && offset > 0) return tagsUrl(offset)
    }
    if (screen in setOf("Artist", "Character", "Category")) {
        return select(".pagination .next a[href], a[rel*=next], .fs-pager a[rel=next]")
            .firstNotNullOfOrNull { nextListing(location(), it.absUrl("href")) }
    }
    if (screen == "Top artists" || screen == "Categories") {
        val params =
            selectFirst(
                    if (screen == "Categories")
                        ".next a[data-block-id=list_categories_categories_list]"
                    else ".next a[data-block-id=list_models_models_list]"
                )
                ?.attr("data-parameters")
                .orEmpty()
        val page =
            params
                .split(';')
                .firstOrNull { it.startsWith("from:") }
                ?.substringAfter(':')
                ?.toIntOrNull()
        if (page != null && page > 1) {
            fun param(k: String) =
                params
                    .split(';')
                    .firstOrNull { it.startsWith(k + ":") }
                    ?.substringAfter(':')
                    ?.takeIf { it.isNotBlank() } ?: base.queryParameter(k)
            val artists = screen == "Top artists"
            return directoryUrl(
                artists,
                param("section").orEmpty(),
                param("sort_by") ?: if (artists) "model_viewed" else "avg_videos_rating",
                page,
            )
        }
    }
    val selector =
        when (screen) {
            "Top characters" -> ".cs-more__a[href]"
            "Comments" -> ".comments-block a[rel*=next],.comments-block .next a[href]"
            "Related videos" ->
                ".js-related-filter .next a[href],.js-related-filter a[rel=next],.related-videos a[rel=next],#related_videos .next a[href]"
            "Tag details",
            "Upload video",
            "Edit upload",
            "Activity",
            "Tag review",
            "Announcements",
            "Report video",
            "Account saves",
            "Member",
            "My profile" -> return null
            else -> ".ma-pager a[rel*=next],.pagination .next a[href],a[rel*=next]"
        }
    for (link in select(selector)) {
        val raw = link.absUrl("href").toHttpUrlOrNull()?.takeIf(::firstParty) ?: continue
        val url = raw.newBuilder().fragment(null).build()
        if (url == base.newBuilder().fragment(null).build()) continue
        val a = base.encodedPath
        val b = url.encodedPath
        if (
            a != b &&
                !((screen in directories || screen in videoLists || screen == "Subscriptions") &&
                    a.replace(Regex("(?<!/playlists)/[0-9]+/$"), "/") ==
                        b.replace(Regex("(?<!/playlists)/[0-9]+/$"), "/"))
        )
            continue
        if (
            url.queryParameterNames.any {
                !it.matches(
                    Regex(
                        "(from[_a-z]*|page|view|q|sort|sort_by|by|period|letter|search|mode|block_id|function)"
                    )
                )
            }
        )
            continue
        if (
            url.queryParameterNames.any {
                (it == "page" || it.startsWith("from")) &&
                    url.queryParameter(it)?.toIntOrNull() == null
            }
        )
            continue
        val next = url.newBuilder()
        if (screen == "Top characters")
            for (k in listOf("by", "sort", "period", "view")) base.queryParameter(k)?.let {
                next.setQueryParameter(k, it)
            }
        return next.build().toString()
    }
    return null
}

internal fun parseMemberPage(doc: Document, screen: String): MemberPage {
    val links = linkedMapOf<String, Destination>()
    fun collect(
        selector: String,
        allowed: Set<String>,
        container: String = "",
        subtitle: String = "",
    ) {
        for (a in doc.select(selector)) {
            val url = a.absUrl("href")
            val page = routeOf(url)
            val route = page?.screen ?: if (catalogUrl(url)) "Browse" else continue
            if (route !in allowed) continue
            val name =
                a.caption(".thumb_title,.name,.ma-pl__t,.ma-p__t,.ma-msg__name")
                    .ifBlank { a.text() }
                    .ifBlank { a.attr("title") }
            if (name.isBlank()) continue
            val detail =
                if (container.isEmpty()) "" else a.closest(container)?.caption(subtitle).orEmpty()
            val dest = page?.key?.ifBlank { url } ?: url
            links[dest] = Destination(name.take(150), route, dest, detail.take(180))
        }
    }
    val paragraphs = mutableListOf<String>()
    when (screen) {
        "Community" ->
            collect(
                ".cp-cr__n a,.cp-pr__n a,.cp-li__n a,a.cp-cr__n,a.cp-pr__n,a.cp-li__n",
                setOf("Member"),
                ".cp-cr,.cp-pr,.cp-li",
                ".cp-st,.cp-li__s",
            )
        "Top contributors" ->
            collect(".cp-tgr a[href]", setOf("Member"), ".cp-li", ".cp-li__s,.cp-li__v")
        "Subscriptions" ->
            subscriptionTopics(doc).forEach { t ->
                links[t.url] =
                    Destination(t.name, t.kind.route.ifEmpty { "Browse" }, t.url, t.kind.label)
            }
        "Comments" -> collect(".vp-credits a[href]", setOf("Member"))
        "Public playlists",
        "Member playlists" ->
            collect(
                ".list-playlists a.th,.ma-main a[href*=/playlists/],.ma-grid a[href*=/playlists/],a[href*=/playlists/]",
                setOf("Online playlist"),
                ".thumb,.ma-pl",
                ".thumb_info,.ma-pl__m",
            )
        "Top artists",
        "Categories",
        "Top characters",
        "Tag dictionary" ->
            collect(
                "a.wrap_item,.thumb a.th,a.cs-nm,.cs-top__n a,a.cs-top__n,a.twt-row__n",
                setOf("Browse"),
                ".item,.twt-row,.thumb,.cs-run",
                ".count,.twt-row__v,.cs-chg",
            )
        "Inbox" ->
            collect(
                "a[href*=/my/messages/]",
                setOf("Conversation"),
                "[data-rdm-conv]",
                ".ma-conv__time,time",
            )
        "Conversation" ->
            doc.select(
                    ".ma-chat__body [data-message-id],.ma-bubble,.ma-msg__text,.ma-message__text,.message-text,.message .text,.ma-chat__text"
                )
                .forEach { paragraphs += it.text() }
        "Terms & privacy",
        "Copyright help" -> {
            val body =
                doc.selectFirst(
                    ".main-container .empty-content,.main-content .content_general,.main-container"
                ) ?: unsupported()
            paragraphs +=
                body
                    .wholeText()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .toList()
        }
    }
    val comments =
        if (screen != "Comments") emptyList()
        else
            doc.select(".list-comments [data-comment-id]")
                .mapNotNull {
                    val a = it.selectFirst(".comment-info .inner a[href*=/members/]")
                    val author =
                        a?.absUrl("href")
                            ?.takeIf { url -> routeOf(url)?.screen == "Member" }
                            .orEmpty()
                    val text = it.caption(".coment-text,.comment-text,.comment-body")
                    val id = it.attr("data-comment-id").toLongOrNull() ?: return@mapNotNull null
                    if (text.isBlank()) return@mapNotNull null
                    Comment(
                        id.toString(),
                        a?.text()?.ifBlank { null } ?: "Member",
                        author,
                        it.caption(".comment-info .date"),
                        text,
                        listOf("data-parent-id", "data-reply-to", "data-parent-comment-id")
                            .map { key -> it.attr(key) }
                            .firstOrNull { value -> (value.toLongOrNull() ?: 0) > 0 }
                            ?: it.parent()
                                ?.closest("[data-comment-id]")
                                ?.attr("data-comment-id")
                                .orEmpty(),
                    )
                }
                .distinctBy { it.id }
    val clips =
        when (screen) {
            in videoLists,
            "Artist",
            "Category",
            "Character" ->
                Rule34Video.parseCards(doc).values.filter { it.id != siteId(doc.location()) }
            "Related videos" -> Rule34Video.relatedClips(doc)
            else -> emptyList()
        }
    return MemberPage(
        if (
            (screen in directories &&
                screen !in setOf("Categories", "Top characters", "Top artists")) ||
                screen in videoLists &&
                    screen !in
                        setOf("Online playlist", "My uploads", "Member videos", "Member favorites")
        )
            Document(doc.location())
        else doc,
        links.values.toList(),
        comments,
        clips,
        paragraphs,
        doc.nextMemberPage(screen),
    )
}

internal fun favoriteFields(
    url: String,
    type: String,
    playlist: String? = null,
): Map<String, String> {
    val id = siteId(url)?.removePrefix("r34v-") ?: unsupported()
    require(type in setOf("0", "1", "10"))
    return buildMap {
        put("video_id", id)
        put("fav_type", type)
        if (type == "10")
            put(
                "playlist_id",
                requireNotNull(playlist?.toLongOrNull()?.takeIf { it > 0 }).toString(),
            )
    }
}

internal fun tagsUrl(offset: Int) =
    site("tag_wiki.php?action=tags&view=popular&offset=$offset&limit=50")

internal fun directoryPage(url: String, ranks: Boolean, result: org.json.JSONObject): MemberPage {
    if (result.optString("status") != "ok") unsupported()
    val rows = result.optJSONArray(if (ranks) "rows" else "items") ?: unsupported()
    val links =
        (0 until rows.length())
            .mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val dest = site().toHttpUrl().resolve(row.optString("url"))?.toString().orEmpty()
                if (ranks) {
                    val rank = row.optInt("rank", index + 1)
                    val details =
                        "" +
                            row.optInt("points") +
                            " points · " +
                            row.optInt("checked") +
                            " checked"
                    if (row.optBoolean("anonymous") || routeOf(dest)?.screen != "Member")
                        Destination("$rank. Anonymous", "Anonymous", "rank-$index", details)
                    else Destination("$rank. " + row.optString("name"), "Member", dest, details)
                } else {
                    if (!catalogUrl(dest) || dest == site()) return@mapNotNull null
                    Destination(
                        row.optString("n"),
                        "Browse",
                        dest,
                        "" + row.optInt("v") + " videos",
                    )
                }
            }
            .distinctBy { it.url }
    val offset = result.optInt("offset") + rows.length()
    val next =
        if (!ranks && rows.length() > 0 && offset < result.optInt("total")) tagsUrl(offset)
        else null
    return MemberPage(Document(url), links, next = next)
}
