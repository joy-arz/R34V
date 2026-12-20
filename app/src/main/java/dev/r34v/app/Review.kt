package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.FactCheck
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.jsoup.nodes.Document

internal fun announcements(doc: Document) =
    doc.select(
            ".site-announcement,.announcement,[data-announcement],.ma-notice,.ma-notification,[data-notification],.news-item,.site-notice"
        )
        .map { it.text().trim() }
        .filter { it.isNotBlank() }
        .distinct()

private fun JSONObject.rows(key: String): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}

private suspend fun MemberClient.reviewData(action: String): JSONObject {
    val result = json(site("community_review.php?action=" + action), site("review/"))
    if (result.optString("status") != "ok") unsupported()
    return result
}

@Composable
internal fun ActivityScreen(v: Library, personal: Boolean) {
    var refresh by remember { mutableIntStateOf(0) }
    val notices = remember { mutableStateListOf<String>() }
    val errors = remember { mutableStateListOf<String>() }
    val conversations = remember { mutableStateListOf<Destination>() }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(refresh) {
        loading = true
        notices.clear()
        errors.clear()
        conversations.clear()
        for (path in if (personal) listOf("my/", "my/messages/", "") else listOf("")) {
            try {
                val doc = v.member.page(site(path))
                notices.addAll(announcements(doc))
                if (path == "my/messages/")
                    conversations.addAll(parseMemberPage(doc, "Inbox").links.take(6))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors.add(sourceMessage(e))
            }
        }
        loading = false
    }
    MemberColumn {
        Section("Site notices", "Refresh") { refresh++ }
        if (loading) LinearProgressIndicator(color = Red)
        errors.distinct().forEach { Label(it, 14, Tint) }
        if (!loading && notices.isEmpty() && errors.isEmpty())
            Label("No current announcements.", 15, Muted)
        notices.distinct().forEach {
            Label(it, 15, mod = Modifier.padding(vertical = 10.dp))
            HorizontalDivider(color = Panel)
        }
        if (personal) {
            Section("Recent conversations", "Inbox") { v.go("Inbox") }
            conversations.forEach {
                Entry(it.title, icons.MailOutline, it.detail) { v.go(it.screen, it.url) }
            }
            Entry(
                "Review activity",
                androidx.compose.material.icons.Icons.AutoMirrored.Rounded.FactCheck,
                "Tag changes, checks and notices",
            ) {
                v.go("Tag review")
            }
        }
    }
}

private data class ReviewAction(
    val title: String,
    val action: String,
    val fields: Map<String, String>,
)

@Composable
internal fun ReviewScreen(v: Library) {
    val client = v.member
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf("state") }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<JSONObject?>(null) }
    var state by remember { mutableStateOf<JSONObject?>(null) }
    var question by remember { mutableStateOf<JSONObject?>(null) }
    var confirm by remember { mutableStateOf<ReviewAction?>(null) }
    val items = remember { mutableStateListOf<JSONObject>() }
    var more by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(1) }
    fun select(name: String) {
        tab = name
        page = 1
        refresh++
        confirm = null
        question = null
    }
    LaunchedEffect(tab, refresh, page) {
        loading = true
        error = ""
        more = false
        if (page == 1) {
            result = null
            items.clear()
        }
        try {
            val suffix =
                when (tab) {
                    "my_changes",
                    "my_checks" -> "&status=all&page=$page"
                    "mod_changes" -> "&range=24h&page=$page"
                    else -> ""
                }
            val response = client.reviewData(tab + suffix)
            if (tab == "state") state = response
            if (tab == "mod_state" && !response.has("moderator")) unsupported()
            result = response
            items.addAll(response.rows("items"))
            more = page < response.optInt("pages") && response.rows("items").isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = sourceMessage(e)
        } finally {
            if (isActive) loading = false
        }
    }
    fun send(op: ReviewAction) {
        if (busy || loading) return
        busy = true
        error = ""
        confirm = null
        scope.launch {
            try {
                val reply = client.review(op.action, op.fields)
                if (op.action == "next")
                    question =
                        reply.optJSONObject("question")
                            ?: throw SiteError("No questions available.")
                else {
                    ctx.note("Saved")
                    select(tab)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = sourceMessage(e)
            } finally {
                busy = false
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (!busy && question == null)
            Strip {
                for ((name, label) in
                    mapOf(
                        "state" to "Review",
                        "my_changes" to "My changes",
                        "my_checks" to "My checks",
                        "desk_state" to "Notices",
                        "mod_state" to "Moderation",
                    )) {
                    Pill(label, tab == name || name == "mod_state" && tab.startsWith("mod_")) {
                        select(name)
                    }
                }
            }
        if (busy || loading)
            LinearProgressIndicator(color = Red, modifier = Modifier.fillMaxWidth())
        if (error.isNotEmpty()) {
            Label(error, 15, Tint)
            if (question == null) Pill("Refresh") { select(tab) }
        }
        val info = result
        if (info != null)
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 30.dp),
            ) {
                item {
                    if (tab == "state") {
                        if (info.optBoolean("eligible")) {
                            val q = question
                            if (q == null)
                                Button(
                                    onClick = { send(ReviewAction("Review", "next", emptyMap())) },
                                    enabled = !busy,
                                ) {
                                    Text("Review next tag")
                                }
                            else key(q) { ReviewQuestion(v, q, state!!, busy) { send(it) } }
                        } else
                            Label(
                                "Tag reviews require an eligible account. You can still browse the leaderboard.",
                                15,
                                Muted,
                            )
                        if (question == null) {
                            Entry("Tagging leaderboard", icons.Leaderboard) {
                                v.go("Tagging leaderboard")
                            }
                            Section("Leaderboard identity")
                            Strip {
                                Pill("Show name") {
                                    confirm =
                                        ReviewAction(
                                            "Show your name publicly on the leaderboard?",
                                            "lb_name",
                                            mapOf("value" to "1"),
                                        )
                                }
                                Pill("Anonymous") {
                                    confirm =
                                        ReviewAction(
                                            "Hide your name on the leaderboard?",
                                            "lb_name",
                                            mapOf("value" to "0"),
                                        )
                                }
                            }
                        }
                    }
                    if (tab == "mod_state") {
                        Section("Moderator tools")
                        Entry("Escalations", icons.Flag) { select("mod_escalations") }
                        Entry("Recent changes", icons.History, "Last 24 hours") {
                            select("mod_changes")
                        }
                    }
                    if (tab == "desk_state") {
                        val rows = info.optJSONObject("trusted_path")?.rows("notices").orEmpty()
                        if (rows.isEmpty()) Label("No review notices.", 15, Muted)
                        rows.forEach { notice ->
                            Label(
                                listOf("family", "kind", "status", "message")
                                    .map { notice.optString(it) }
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · "),
                                15,
                            )
                            val id = notice.optString("id")
                            if (id.isNotBlank())
                                Pill("Mark read") {
                                    send(
                                        ReviewAction("Read", "desk_notice_seen", mapOf("id" to id))
                                    )
                                }
                        }
                    }
                    if (
                        tab in setOf("my_changes", "my_checks", "mod_changes", "mod_escalations") &&
                            items.isEmpty() &&
                            !loading
                    )
                        Label("No entries available.", 15, Muted)
                }
                items(items.size) { i ->
                    val row = items[i]
                    val video = row.optJSONObject("video")
                    val url =
                        site()
                            .toHttpUrl()
                            .resolve(video?.optString("url").orEmpty())
                            ?.toString()
                            .orEmpty()
                    val heading =
                        video?.optString("title").orEmpty().ifBlank { row.optString("tag") }
                    if (watchPage(url)) Entry(heading, icons.PlayArrow) { v.openLive(url) }
                    else Label(heading, 16, bold = true)
                    Label(
                        listOf("tag", "action", "answer", "state", "status", "reason", "why", "at")
                            .map { row.optString(it) }
                            .filter { it.isNotBlank() && it != "null" }
                            .joinToString(" · "),
                        14,
                        Muted,
                    )
                    if (
                        tab == "mod_escalations" &&
                            row.optString("status") == "open" &&
                            row.optLong("check_id") > 0
                    ) {
                        Strip {
                            mapOf("right" to "Keep", "wrong" to "Undo", "owner" to "Send to admin")
                                .forEach { (verdict, label) ->
                                    Pill(label) {
                                        confirm =
                                            ReviewAction(
                                                label + " · " + heading + "?",
                                                "mod_resolve",
                                                mapOf(
                                                    "check_id" to row.getString("check_id"),
                                                    "verdict" to verdict,
                                                ),
                                            )
                                    }
                                }
                        }
                    }
                    if (
                        tab == "mod_changes" &&
                            row.optBoolean("can_undo") &&
                            row.optLong("change_id") > 0
                    ) {
                        var reason by remember(row) { mutableStateOf("") }
                        MemberField("Reason visible to author", reason) { reason = it.take(200) }
                        if (reason.isNotBlank())
                            Pill("Undo change") {
                                confirm =
                                    ReviewAction(
                                        "Undo this change and notify the author?",
                                        "mod_undo",
                                        mapOf(
                                            "change_id" to row.optLong("change_id").toString(),
                                            "reason" to "other",
                                            "note" to reason,
                                        ),
                                    )
                            }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Panel)
                }
                if (more) item { LaunchedEffect(page) { page++ } }
            }
    }
    confirm?.let { op ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(op.title) },
            confirmButton = { TextButton(onClick = { send(op) }) { Text("Confirm") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ReviewQuestion(
    v: Library,
    q: JSONObject,
    state: JSONObject,
    busy: Boolean,
    send: (ReviewAction) -> Unit,
) {
    val frames =
        q.optJSONObject("video")
            ?.rows("frames")
            .orEmpty()
            .mapNotNull {
                site().toHttpUrl().resolve(it.optString("url"))?.toString()?.takeIf(::siteMedia)
            }
            .distinct()
    val seen = remember { mutableStateListOf<Int>() }
    var index by remember { mutableIntStateOf(0) }
    var elapsed by remember { mutableStateOf(false) }
    val required = minOf(state.optInt("min_frames", 4).coerceAtLeast(1), frames.size)
    val peer = q.optJSONObject("peer")
    LaunchedEffect(q) {
        delay(state.optLong("min_answer_ms", 500).coerceAtLeast(500))
        elapsed = true
    }
    Section(if (peer != null) "Was this change correct?" else "Does this tag apply?")
    Label(
        listOf(peer?.optString("action").orEmpty(), q.optString("tag"))
            .filter { it.isNotBlank() }
            .joinToString(" · "),
        18,
        bold = true,
    )
    if (frames.isEmpty()) {
        Label("This question has no supported preview frames.", 14, Muted)
        return
    }
    key(index) {
        val selected = index
        coil.compose.AsyncImage(
            model = frames[selected],
            imageLoader = v.images,
            contentDescription = "Frame " + (selected + 1),
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            onSuccess = { if (selected !in seen) seen.add(selected) },
        )
    }
    Strip { frames.indices.forEach { i -> Pill((i + 1).toString(), i == index) { index = i } } }
    Label(
        "Reviewed " + seen.size + " of " + frames.size + " frames · " + required + " required",
        14,
        Muted,
    )
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    if (elapsed && seen.size >= required && !busy && q.optString("token").isNotBlank()) {
        Strip {
            for ((code, label) in mapOf("yes" to "Yes", "no" to "No", "unsure" to "Not sure")) {
                Pill(label) {
                    if (owner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED)
                        send(
                            ReviewAction(
                                label,
                                "answer",
                                mapOf(
                                    "token" to q.getString("token"),
                                    "answer" to code,
                                    "visible" to "1",
                                    "played" to "0",
                                    "frames_seen" to minOf(8, seen.size).toString(),
                                    "also" to "",
                                    "actually" to "",
                                ),
                            )
                        )
                }
            }
        }
    }
}
