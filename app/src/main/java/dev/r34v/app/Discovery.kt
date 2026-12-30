package dev.r34v.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Element

internal val contentTypes =
    linkedMapOf(
        "" to "All types",
        "2109" to "Straight",
        "192" to "Gay",
        "15" to "Futa",
        "4747" to "Music",
        "1821" to "Iwara",
    )

internal fun typedUrl(url: String, type: String): String {
    require(type in contentTypes)
    return url.toHttpUrl()
        .newBuilder()
        .removeAllQueryParameters("flag1")
        .removeAllQueryParameters("rd_flag1")
        .apply {
            if (type.isNotEmpty()) {
                addQueryParameter("flag1", type)
                addQueryParameter("rd_flag1", "1")
            }
        }
        .build()
        .toString()
}

@Composable
internal fun <T> Choice(label: String, current: T, options: Map<T, String>, select: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Pill(label, image = icons.ArrowDropDown) { open = true }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.heightIn(max = 390.dp),
        ) {
            options.forEach { (k, title) ->
                DropdownMenuItem(
                    text = { Label(title, 15, if (k == current) Tint else Paper, lines = 2) },
                    onClick = {
                        open = false
                        select(k)
                    },
                    trailingIcon = { if (k == current) Icon(icons.Check, null, tint = Tint) },
                )
            }
        }
    }
}

internal fun publishedTime(raw: String, now: Long = System.currentTimeMillis()): Long {
    val s = raw.substringAfter("Submitted:").trim()
    if (s.isBlank()) return 0
    if (s.equals("just now", true)) return now
    val rel =
        Regex(
                """(?i)\b(\d+|an?|one)\s*(second|sec|minute|min|hour|hr|day|week|month|year)s?\s+ago"""
            )
            .find(s)
    if (rel != null) {
        val n = rel.groupValues[1].toLongOrNull() ?: 1L
        val unit =
            when (rel.groupValues[2].lowercase()) {
                "second",
                "sec" -> 1L
                "minute",
                "min" -> 60L
                "hour",
                "hr" -> 3600L
                "day" -> 86400L
                "week" -> 604800L
                "month" -> 2592000L
                else -> 31536000L
            }
        val interval = 1000L * unit
        return now / interval * interval - n * interval
    }
    runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        .getOrNull()
        ?.let {
            return it
        }
    for (format in listOf("yyyy-MM-dd", "MMM d, yyyy", "dd.MM.yyyy", "d MMM yyyy", "MM/dd/yyyy")) {
        runCatching {
                LocalDate.parse(s, DateTimeFormatter.ofPattern(format, Locale.ENGLISH))
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli()
            }
            .getOrNull()
            ?.let {
                return it
            }
    }
    return 0
}

internal fun Element.posted(): Long {
    val date =
        selectFirst("time[datetime],.added,.ma-v__date,.ma-v__m time,[data-post-date]")
            ?: selectFirst(".ma-v__m > span:nth-child(2)")
    if (date == null) return 0L
    return sequenceOf(
            date.attr("datetime"),
            date.attr("data-post-date"),
            date.attr("title"),
            date.text(),
        )
        .map { publishedTime(it) }
        .firstOrNull { it > 0 } ?: 0
}

internal fun Library.suppressed(label: String): Boolean {
    fun normalize(s: String) = s.trim().lowercase().replace(Regex("[-_ ]+"), " ")
    val term = " " + normalize(label) + " "
    return (ids("Muted") + topics("Blocked").map { it.name }).any {
        it.isNotBlank() && term.contains(" " + normalize(it) + " ")
    }
}

internal fun Library.hideVideo(clip: Clip) {
    val id = siteId(clip.uri) ?: return
    if (id !in ids("Hidden videos")) toggle("Hidden videos", id)
    if (current?.uri == clip.uri) stopPlayback()
    dialog = null
}

@Composable
internal fun DirectoryFilter(data: MemberLoad, doc: org.jsoup.nodes.Document) {
    val screen = data.page.screen
    val url = doc.location().toHttpUrl()
    when (screen) {
        "Top artists",
        "Categories" -> {
            val artists = screen == "Top artists"
            val letter = url.queryParameter("section").orEmpty()
            val sort =
                url.queryParameter("sort_by")
                    ?: if (artists) "model_viewed" else "avg_videos_rating"
            fun load(section: String = letter, order: String = sort) {
                data.refresh(directoryUrl(artists, section, order, 1))
            }
            Strip {
                if (artists)
                    Choice(
                        letter.ifEmpty { "A–Z" },
                        letter,
                        mapOf("" to "All artists") +
                            ('A'..'Z').associate { it.toString() to it.toString() },
                    ) {
                        load(section = it)
                    }
                val orders =
                    doc.select("a[data-parameters*=sort_by]")
                        .mapNotNull {
                            val id =
                                it.attr("data-parameters")
                                    .substringAfter("sort_by:")
                                    .substringBefore(";")
                            if (
                                id.matches(Regex("[a-z_]+")) &&
                                    !it.attr("data-parameters").contains("from:")
                            )
                                id to it.text().ifEmpty { id.replace('_', ' ') }
                            else null
                        }
                        .toMap()
                if (orders.isNotEmpty())
                    Choice(orders[sort] ?: "Sort", sort, orders) { load(order = it) }
                Pill(if (artists) "Find artist" else "Find category", image = icons.Search) {
                    data.v.entity = if (artists) "model" else "cat"
                    data.v.onlineQuery = ""
                    data.v.chooseSource(true)
                    data.v.go("Search")
                }
            }
        }
        "Top characters" ->
            Strip {
                val by = url.queryParameter("by").orEmpty()
                val period = url.queryParameter("period").orEmpty()
                fun rank(k: String, v: String) {
                    val next =
                        url.newBuilder()
                            .removeAllQueryParameters("page")
                            .removeAllQueryParameters(k)
                    if (v.isNotEmpty()) next.setQueryParameter(k, v)
                    data.refresh(next.build().toString())
                }
                val choices =
                    mapOf("" to "Views", "favourites" to "Favorites", "videos" to "Videos")
                Choice(choices[by] ?: "Rank by", by, choices) { rank("by", it) }
                Pill("All time", period == "all") {
                    rank("period", if (period == "all") "" else "all")
                }
                val alpha = url.queryParameter("sort") == "az"
                Pill("A–Z", alpha) { rank("sort", if (alpha) "" else "az") }
            }
    }
}

internal fun directoryUrl(artists: Boolean, section: String, sort: String, page: Int): String {
    val base = if (artists) "top-model/" else "categories/"
    val block = if (artists) "list_models_models_list" else "list_categories_categories_list"
    return site(base)
        .toHttpUrl()
        .newBuilder()
        .addQueryParameter("mode", "async")
        .addQueryParameter("function", "get_block")
        .addQueryParameter("block_id", block)
        .apply { if (section.isNotEmpty()) addQueryParameter("section", section) }
        .addQueryParameter("sort_by", sort)
        .addQueryParameter("from", page.toString())
        .build()
        .toString()
}

@Composable
internal fun EntityResults(v: Library) {
    val kind = v.entity
    val query = v.onlineQuery.trim()
    var cursor by remember(kind, query) { mutableStateOf<String?>(null) }
    val seen = remember(kind, query) { mutableSetOf<String>() }
    var pageFailure by remember(kind, query) { mutableStateOf("") }
    var results by remember(kind, query) { mutableStateOf(emptyList<Destination>()) }
    var status by
        remember(kind, query) {
            mutableStateOf(if (query.length < 2) "Enter at least two characters" else "Searching…")
        }
    var retry by remember { mutableIntStateOf(0) }
    val client = v.browser
    LaunchedEffect(query, kind, client, retry) {
        if (query.length < 2) return@LaunchedEffect
        kotlinx.coroutines.delay(320)
        try {
            results =
                if (kind == "member") {
                    val url =
                        site("members/")
                            .toHttpUrl()
                            .newBuilder()
                            .addQueryParameter("q", query)
                            .build()
                    val page = parseMemberPage(client.page(url.toString()), "Community")
                    seen.add(url.toString())
                    cursor = page.next
                    page.links
                } else {
                    val path =
                        when (kind) {
                            "model" -> "models"
                            "cat" -> "categories"
                            else -> "tags"
                        }
                    val url =
                        site(path + "_json.php")
                            .toHttpUrl()
                            .newBuilder()
                            .addQueryParameter("q", query)
                            .addQueryParameter("id", "true")
                            .build()
                    val rows = client.json(url.toString()).getJSONArray("items")
                    (0 until rows.length()).mapNotNull { i ->
                        val o = rows.getJSONObject(i)
                        val dir = o.optString("dir")
                        val label = o.optString("title")
                        val link =
                            if (dir.isNotBlank())
                                site()
                                    .toHttpUrl()
                                    .newBuilder()
                                    .addPathSegment(path)
                                    .addPathSegment(dir)
                                    .addPathSegment("")
                                    .build()
                                    .toString()
                            else o.optString("url")
                        val t = topic(label, link)
                        if (t != null) Destination(label, t.kind.route, t.url)
                        else if (o.optLong("id") > 0 && label.isNotEmpty())
                            Destination(label, "Filter", o.getLong("id").toString())
                        else null
                    }
                }
            results = results.distinctBy { it.url }.filterNot { v.suppressed(it.title) }
            status = if (results.isEmpty() && cursor == null) "No matches" else ""
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            status = sourceMessage(e)
        }
    }
    androidx.compose.foundation.lazy.LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp)
    ) {
        if (status.isNotBlank())
            item {
                Label(status, 15, Muted)
                if (status != "Searching…" && query.length >= 2) Pill("Try again") { retry++ }
            }
        items(results.size, key = { results[it].url }) { i ->
            val row = results[i]
            Entry(
                row.title,
                if (kind == "member") icons.Person else icons.Tag,
                if (kind == "member") "Uploader videos" else row.detail,
            ) {
                when (row.screen) {
                    "Member" -> v.go("Member videos", row.url.trimEnd('/') + "/videos/")
                    "Filter" -> {
                        v.entity = ""
                        v.searchRequest++
                        v.onlineQuery = ""
                        v.onlineFilter =
                            SearchFilters(
                                tags = listOf(FilterTag(row.url.toLong(), row.title, kind))
                            )
                        v.searchFeed.reset(v.onlineFilter.address(""))
                    }
                    else -> v.go(row.screen, row.url)
                }
            }
        }
        val next = cursor
        if (next != null)
            item("next") {
                if (pageFailure.isNotEmpty()) {
                    Label(pageFailure, 14, Muted)
                    Pill("Retry") { pageFailure = "" }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
                    LaunchedEffect(next, kind, query) {
                        try {
                            val page = parseMemberPage(client.page(next), "Community")
                            seen.add(next)
                            results =
                                (results + page.links.filterNot { v.suppressed(it.title) })
                                    .distinctBy { it.url }
                            cursor = page.next?.takeUnless { it in seen }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            pageFailure = sourceMessage(e)
                        }
                    }
                }
            }
    }
}
