package dev.r34v.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.json.JSONArray
import org.json.JSONObject

internal data class SavedQuery(val term: String, val filters: SearchFilters, val sort: String) {
    fun encode(name: String): String {
        val tags = JSONArray()
        for (t in filters.tags) tags.put(
            JSONObject()
                .put("id", t.id)
                .put("title", t.title)
                .put("kind", t.kind)
                .put("exclude", t.exclude)
        )
        return JSONObject()
            .put("source", "website")
            .put("name", name.trim())
            .put("query", term)
            .put("sort", sort)
            .put("type", filters.type)
            .put("duration", filters.duration)
            .put("hd", filters.hd)
            .put("age", filters.age)
            .put("verified", filters.verified)
            .put("tags", tags)
            .toString()
    }

    companion object {
        fun read(x: JSONObject): SavedQuery {
            val tags = x.getJSONArray("tags")
            return SavedQuery(
                x.getString("query"),
                SearchFilters(
                    x.optString("duration"),
                    x.optString("hd"),
                    x.optString("age"),
                    x.optString("verified"),
                    (0 until tags.length()).map {
                        val t = tags.getJSONObject(it)
                        FilterTag(
                            t.getLong("id"),
                            t.getString("title"),
                            t.getString("kind"),
                            t.optBoolean("exclude"),
                        )
                    },
                    x.optString("type").takeIf { it in contentTypes }.orEmpty(),
                ),
                x.optString("sort"),
            )
        }
    }
}

@Composable
internal fun SaveLiveSearch(v: Library) {
    var edit by remember { mutableStateOf(false) }
    if (!v.privateSession) Pill("Save search", image = icons.BookmarkAdd) { edit = true }
    if (edit)
        SearchName(v.onlineQuery.ifBlank { "Filtered search" }, { edit = false }) { name ->
            val saved = SavedQuery(v.onlineQuery, v.onlineFilter, v.searchFeed.sort).encode(name)
            v.save("Searches", listOf(saved) + v.ids("Searches"))
            edit = false
        }
}

@Composable
private fun SearchName(initial: String, close: () -> Unit, save: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Name this search") },
        text = {
            OutlinedTextField(
                name,
                { name = it.take(100) },
                singleLine = true,
                label = { Text("Search name") },
            )
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { save(name.trim()) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

@Composable
internal fun SavedSearchRow(raw: String, v: Library) {
    val x = remember(raw) { JSONObject(raw) }
    val live = x.optString("source") == "website"
    val term = x.getString("query")
    val name = x.optString("name").ifBlank { term.ifBlank { "Tag search" } }
    var rename by remember(raw) { mutableStateOf(false) }
    val text =
        if (live) "Rule34Video · " + x.optString("sort").replace('_', ' ').ifBlank { "Relevant" }
        else
            "My videos · " +
                (x.getJSONArray("include").strings().map { "+$it" } +
                        x.getJSONArray("exclude").strings().map { "−$it" })
                    .joinToString(" ")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Entry(name, icons.Search, text) {
                v.chooseSource(live)
                if (live) {
                    val q = SavedQuery.read(x)
                    v.entity = ""
                    v.onlineQuery = q.term
                    v.onlineFilter = q.filters
                    v.searchFeed.reset(q.filters.address(q.term), q.sort)
                } else {
                    v.query = term
                    v.includes = x.getJSONArray("include").strings().toSet()
                    v.excludes = x.getJSONArray("exclude").strings().toSet()
                }
                v.go("Search")
            }
        }
        Tool(icons.Edit, "Rename search") { rename = true }
        Tool(icons.DeleteOutline, "Delete search") { v.toggle("Searches", raw) }
    }
    if (rename)
        SearchName(name, { rename = false }) { label ->
            v.save(
                "Searches",
                v.ids("Searches").map {
                    if (it == raw) JSONObject(raw).put("name", label).toString() else it
                },
            )
            rename = false
        }
}
