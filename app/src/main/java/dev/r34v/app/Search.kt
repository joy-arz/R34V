package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl

internal val searchParameters =
    listOf(
        "duration_from",
        "duration_to",
        "is_hd",
        "post_date_from",
        "flag2",
        "tag_ids",
        "temp_skip_items",
        "category_ids",
        "model_ids",
        "flag1",
        "rd_flag1",
    )

internal data class FilterTag(
    val id: Long,
    val title: String,
    val kind: String,
    val exclude: Boolean = false,
)

internal data class SearchFilters(
    val duration: String = "",
    val hd: String = "",
    val age: String = "",
    val verified: String = "",
    val tags: List<FilterTag> = emptyList(),
    val type: String = "",
) {
    fun address(term: String): String {
        val url =
            (if (term.isBlank()) site("search/") else liveSearch(term)).toHttpUrl().newBuilder()
        fun put(k: String, value: String) {
            if (value.isNotEmpty()) url.addQueryParameter(k, value)
        }
        put("duration_from", duration.substringBefore('-').takeUnless { it == "0" }.orEmpty())
        put("duration_to", duration.substringAfter('-', ""))
        put("is_hd", hd)
        put("post_date_from", age)
        put("flag2", verified)
        for ((kind, key) in
            mapOf("tag" to "tag_ids", "cat" to "category_ids", "model" to "model_ids")) {
            val ids = tags.filter { !it.exclude && it.kind == kind }.map { it.id }
            if (ids.isNotEmpty()) put(key, "all," + ids.joinToString(","))
        }
        put(
            "temp_skip_items",
            tags.filter { it.exclude }.joinToString(",") { it.kind + ":" + it.id },
        )
        return typedUrl(url.build().toString(), type)
    }
}

@Composable
internal fun Suggestions(v: Library, submit: () -> Unit) {
    var suggestions by remember { mutableStateOf(emptyList<String>()) }
    var status by remember { mutableStateOf("") }
    val query = v.onlineQuery.trim()
    LaunchedEffect(query, v.privateSession) {
        suggestions = emptyList()
        status = ""
        if (v.privateSession) return@LaunchedEffect
        try {
            if (query.length >= 3) {
                delay(370)
                val array =
                    v.browser
                        .json(
                            site("search_ajax.php")
                                .toHttpUrl()
                                .newBuilder()
                                .addQueryParameter("query", query)
                                .build()
                                .toString()
                        )
                        .getJSONArray("suggestions")
                suggestions =
                    (0 until minOf(array.length(), 12))
                        .map { array.getJSONObject(it).getString("value") }
                        .distinct()
            } else if (query.isEmpty()) {
                suggestions =
                    v.browser
                        .page(site())
                        .select(".search-cloud a")
                        .map { it.text().trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = sourceMessage(e)
        }
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp)) {
        if (query.isNotEmpty()) item { Entry("Search for “$query”", icons.Search) { submit() } }
        if (status.isNotEmpty()) item { Label(status, 14, Muted) }
        if (v.privateSession)
            item { Label("Suggestions are off during a private session.", 14, Muted) }
        if (suggestions.isNotEmpty())
            item { Section(if (query.isEmpty()) "Trending searches" else "Suggestions") }
        items(suggestions.filterNot(v::suppressed)) { term ->
            Entry(
                term,
                if (query.isEmpty())
                    androidx.compose.material.icons.Icons.AutoMirrored.Rounded.TrendingUp
                else icons.Search,
            ) {
                v.onlineQuery = term
                submit()
            }
        }
    }
}

@Composable
internal fun SearchOptions(v: Library, submit: () -> Unit) {
    var state by remember { mutableStateOf(v.onlineFilter) }
    var text by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("tag") }
    var matches by remember { mutableStateOf(emptyList<FilterTag>()) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(text, kind) {
        matches = emptyList()
        message = ""
        if (text.trim().length < 2) return@LaunchedEffect
        delay(400)
        try {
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
                    .addQueryParameter("q", text.trim())
                    .addQueryParameter("id", "true")
                    .build()
            val rows = v.browser.json(url.toString()).getJSONArray("items")
            matches =
                (0 until minOf(8, rows.length())).mapNotNull {
                    val row = rows.getJSONObject(it)
                    val id = row.optLong("id")
                    if (id <= 0) null else FilterTag(id, row.optString("title"), kind)
                }
            if (matches.isEmpty()) message = "No matches"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = sourceMessage(e)
        }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Row {
            TextButton(
                onClick = {
                    state = SearchFilters()
                    text = ""
                }
            ) {
                Text("Reset")
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    v.onlineFilter = state
                    submit()
                }
            ) {
                Text("Apply filters")
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            @Composable
            fun options(
                title: String,
                current: String,
                values: Map<String, String>,
                change: (String) -> Unit,
            ) {
                Section(title)
                Strip {
                    values.forEach { (id, label) -> Pill(label, current == id) { change(id) } }
                }
            }
            options(
                "Include or exclude",
                kind,
                mapOf("tag" to "Tags", "model" to "Artists", "cat" to "Categories"),
            ) {
                kind = it
                text = ""
            }
            for (tag in state.tags) Entry(
                tag.title,
                if (tag.exclude) icons.RemoveCircleOutline else icons.AddCircleOutline,
                if (tag.exclude) "Excluded · Tap to remove" else "Included · Tap to remove",
            ) {
                state = state.copy(tags = state.tags - tag)
            }
            MemberField("Find a filter", text) { text = it.take(90) }
            if (message.isNotEmpty()) Label(message, 14, Muted)
            matches.forEach { m ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Label(m.title, 15, mod = Modifier.weight(1f))
                    for (exclude in listOf(false, true)) Tool(
                        if (exclude) icons.RemoveCircleOutline else icons.AddCircleOutline,
                        if (exclude) "Exclude " + m.title else "Include " + m.title,
                    ) {
                        state =
                            state.copy(
                                tags =
                                    state.tags.filterNot { it.kind == m.kind && it.id == m.id } +
                                        m.copy(exclude = exclude)
                            )
                        text = ""
                    }
                }
            }
            Choice(contentTypes.getValue(state.type), state.type, contentTypes) {
                state = state.copy(type = it)
            }
            options(
                "Duration",
                state.duration,
                mapOf(
                    "" to "Any",
                    "0-60" to "Under 1 min",
                    "60-300" to "1–5 min",
                    "300-1200" to "5–20 min",
                    "1200-" to "20+ min",
                ),
            ) {
                state = state.copy(duration = it)
            }
            options(
                "Quality",
                state.hd,
                mapOf("" to "Any", "1" to "720p+", "2" to "1080p+", "3" to "4K"),
            ) {
                state = state.copy(hd = it)
            }
            options(
                "Uploaded",
                state.age,
                mapOf(
                    "" to "Any time",
                    "1" to "Today",
                    "3" to "Past week",
                    "4" to "Past month",
                    "6" to "Past year",
                ),
            ) {
                state = state.copy(age = it)
            }
            options(
                "Uploader",
                state.verified,
                mapOf("" to "Any", "1" to "Verified", "2" to "Unverified"),
            ) {
                state = state.copy(verified = it)
            }
        }
    }
}

@Composable
internal fun Feedback(clip: Clip, v: Library, feed: SiteFeed) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    Strip {
        for ((kind, title) in mapOf("seen" to "Seen", "not_interested" to "Not interested")) {
            Pill(title) {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            v.member.feedback(siteId(clip.uri)!!.removePrefix("r34v-"), kind)
                            feed.rows.removeAll { it.uri == clip.uri }
                            ctx.note("Recommendation updated")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ctx.note(sourceMessage(e))
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
    }
}
