package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal fun wikiAddress(url: String): String {
    require(catalogUrl(url))
    val parts = url.toHttpUrl().pathSegments
    val kind =
        when (parts.first()) {
            "categories" -> "cat"
            "models" -> "model"
            "tags" -> "tag"
            else -> unsupported()
        }
    return site("tag_wiki.php")
        .toHttpUrl()
        .newBuilder()
        .addQueryParameter("action", "panel")
        .addQueryParameter("t", kind)
        .addQueryParameter("dir", parts[1])
        .build()
        .toString()
}

@Composable
internal fun Wiki(url: String) {
    val v = LocalLibrary.current
    var entry by remember(url) { mutableStateOf<JSONObject?>(null) }
    var error by remember(url) { mutableStateOf("") }
    LaunchedEffect(url) {
        try {
            entry =
                v.browser.json(wikiAddress(url), site("tags/")).optJSONObject("entry")
                    ?: unsupported()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = sourceMessage(e)
        }
    }
    val info = entry
    if (info != null) {
        Section(info.optString("n"))
        topic(info.optString("n"), url)?.let { TopicControls(it) }
        Label(
            listOf(info.optString("group_name"), info.optInt("v").toString() + " videos")
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            14,
            Muted,
        )
        for ((k, title) in
            mapOf(
                "definition_html" to "Definition",
                "counts_html" to "Include",
                "not_counts_html" to "Exclude",
            )) {
            val value = Jsoup.parseBodyFragment(info.optString(k)).text()
            if (value.isNotBlank()) {
                Label(title, 14, Tint, true, Modifier.padding(top = 12.dp))
                Label(value, 15)
            }
        }
        for ((k, title) in
            mapOf(
                "a" to "Aliases",
                "confused" to "Often confused with",
                "part_of" to "Part of",
                "parts" to "Includes",
                "either_or" to "Alternatives",
            )) {
            val values = info.optJSONArray(k) ?: continue
            val names =
                (0 until values.length())
                    .mapNotNull {
                        when (val a = values.opt(it)) {
                            is String -> a
                            is JSONObject -> a.optString("n")
                            else -> null
                        }
                    }
                    .filter { it.isNotBlank() }
            if (names.isNotEmpty())
                Label(
                    title + " · " + names.joinToString(", "),
                    14,
                    Muted,
                    mod = Modifier.padding(top = 10.dp),
                )
        }
    } else if (error.isNotBlank()) Label(error, 14, Muted) else LinearProgressIndicator(color = Red)
    Entry("Browse videos", icons.PlayArrow) { v.openLive(url) }
}

@Composable
internal fun CompareTags() {
    val v = LocalLibrary.current
    val picked = remember { mutableStateListOf<Pair<FilterTag, String>>() }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Pair<FilterTag, String>>()) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        results = emptyList()
        message = ""
        if (query.trim().length < 2) return@LaunchedEffect
        delay(350)
        try {
            val url =
                site("tags_json.php")
                    .toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("q", query.trim())
                    .addQueryParameter("id", "true")
                    .build()
            val rows = v.browser.json(url.toString()).getJSONArray("items")
            results =
                (0 until minOf(rows.length(), 8)).mapNotNull { i ->
                    val row = rows.getJSONObject(i)
                    val tag = FilterTag(row.getLong("id"), row.getString("title"), "tag")
                    if (picked.any { it.first.id == tag.id }) null
                    else
                        tag to
                            site("tags/")
                                .toHttpUrl()
                                .newBuilder()
                                .removePathSegment(1)
                                .addPathSegment(row.getString("dir"))
                                .addPathSegment("")
                                .build()
                                .toString()
                }
            if (results.isEmpty()) message = "No other matches"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = sourceMessage(e)
        }
    }
    MemberColumn {
        picked.toList().forEach { pair ->
            Entry(pair.first.title, icons.Close, "Remove from comparison") { picked.remove(pair) }
        }
        if (picked.size < 2) {
            MemberField(if (picked.isEmpty()) "First tag" else "Second tag", query) { query = it }
            if (message.isNotBlank()) Label(message, 14, Muted)
            results.forEach { pair ->
                Entry(pair.first.title, icons.Add) {
                    if (picked.size < 2 && pair !in picked) picked.add(pair)
                    query = ""
                    results = emptyList()
                }
            }
        } else
            Primary("Find videos with both tags") {
                v.openLive(SearchFilters(tags = picked.map { it.first }).address(""))
            }
        picked.toList().forEach { pair ->
            HorizontalDivider(color = Panel)
            Wiki(pair.second)
        }
    }
}

@Composable
internal fun IndexProfile(data: MemberLoad, doc: Document) {
    val url = data.page.key
    val v = data.v
    Column {
        val name = doc.caption("h1.title,h1")
        Label(name, 20, bold = true)
        topic(name, url)?.let {
            TopicControls(it)
            WebsiteSubscription(data, doc)
        }
        val summary = doc.caption(".brand_inform,.artist-description")
        if (summary.isNotEmpty()) Label(summary.take(800), 14, Muted)
        if (data.page.screen == "Character") Wiki(url)
        if (data.page.screen == "Category") {
            val related =
                doc.select(
                        ".brand_inform a[href*=/categories/],.category-info a[href*=/categories/],.related-categories a[href]"
                    )
                    .mapNotNull { topic(it.text(), it.absUrl("href")) }
                    .filter { it.kind == Kind.CATEGORY && it.url != url }
                    .distinctBy { it.url }
            if (related.isNotEmpty()) Strip { related.forEach { t -> Pill(t.name) { t.open(v) } } }
        }
        Strip {
            doc.select(".fs-sortlinks a[data-sort]")
                .distinctBy { it.attr("data-sort") }
                .forEach { a ->
                    val link = a.absUrl("href")
                    if (catalogUrl(link) && a.text().isNotBlank())
                        Pill(a.text()) { v.openLive(link) }
                }
        }
        val clips = data.pages.firstOrNull()?.clips.orEmpty()
        BatchEntry(clips)
    }
}
