package dev.r34v.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

internal fun Library.enqueueVideos(
    clips: List<Clip>,
    start: Boolean = false,
    shuffle: Boolean = false,
) {
    val ordered =
        clips
            .distinctBy { siteId(it.uri) ?: it.id }
            .filterNot(::muted)
            .let { if (shuffle) it.shuffled() else it }
    if (ordered.isEmpty()) return
    keepAll(ordered)
    val keys = ordered.map { it.id }
    save("Queue", if (start) keys else ids("Queue") + keys)
    if (start) {
        queueRun = true
        play(ordered.first())
    }
}

@Composable
internal fun OnlineCollection(data: MemberLoad) {
    val v = data.v
    val ctx = LocalContext.current
    val screen = data.page.screen
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<Job?>(null) }
    var count by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(false) }
    if (data.pages.none { it.clips.isNotEmpty() }) return
    fun collect(operation: String) {
        if (running != null) return
        count = 0
        running =
            scope.launch {
                try {
                    val result = linkedMapOf<String, Clip>()
                    val seen = mutableSetOf<String>()
                    var next = data.next
                    var page = data.pages.flatMap { it.clips }
                    do {
                        for (item in page) {
                            if (result.containsKey(item.id)) continue
                            val c = v.card(item)
                            if (v.needsCheck(c)) v.loadCredits(c)
                            val video = v.card(item)
                            if (
                                !v.needsCheck(video) &&
                                    !v.muted(video) &&
                                    video.title.contains(data.filter, true)
                            )
                                result[item.id] = video
                        }
                        count = result.size
                        val cursor = next ?: break
                        if (!seen.add(cursor)) break
                        val more =
                            withContext(Dispatchers.IO) {
                                parseMemberPage(data.client.page(cursor), screen)
                            }
                        page = more.clips
                        next = more.next
                    } while (isActive)
                    ensureActive()
                    val clips = result.values.toList()
                    if (clips.isEmpty()) {
                        ctx.note("No matching videos")
                        return@launch
                    }
                    when (operation) {
                        "Copy" -> {
                            val key =
                                when (screen) {
                                    "Favorites" -> "Favourites"
                                    "Watch later online" -> "Watch later"
                                    else -> "playlist:" + name.trim()
                                }
                            v.keepAll(clips)
                            v.save(key, v.ids(key) + clips.map { it.id })
                            ctx.note("Copied to device list")
                        }
                        "Queue" -> {
                            v.enqueueVideos(clips)
                            ctx.note("Added to queue")
                        }
                        else -> v.enqueueVideos(clips, true, operation == "Shuffle")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignedOut) {
                    if (data.client === v.member) v.clearSession()
                } catch (e: Exception) {
                    ctx.note(sourceMessage(e))
                } finally {
                    running = null
                }
            }
    }
    var copying by remember { mutableStateOf(false) }
    if (running != null) Strip { Pill("Cancel · " + count + " videos") { running?.cancel() } }
    else
        Strip {
            Tool(icons.Search, "Filter videos") {
                filter = !filter
                if (!filter) data.filter = ""
            }
            Pill("Play all", true, icons.PlayArrow) { collect("Play") }
            Pill("Shuffle", image = icons.Shuffle) { collect("Shuffle") }
            Pill("Queue", image = icons.QueuePlayNext) { collect("Queue") }
            if (screen != "Website history")
                Pill("Copy to device", image = icons.BookmarkBorder) {
                    name =
                        data.pages
                            .firstOrNull()
                            ?.document
                            ?.caption("h1")
                            .orEmpty()
                            .take(60)
                            .ifBlank { "Saved videos" }
                    copying = true
                }
        }
    if (filter) MemberField("Find in this list", data.filter) { data.filter = it.take(120) }
    if (copying)
        AlertDialog(
            onDismissRequest = { copying = false },
            title = { Text("Copy links to this device?") },
            text = {
                Column {
                    Text(
                        "Matching videos will be added to your local list. Existing entries stay in place."
                    )
                    if (screen !in setOf("Favorites", "Watch later online"))
                        MemberField("Device playlist", name) { name = it.take(80) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        copying = false
                        collect("Copy")
                    },
                ) {
                    Text("Copy")
                }
            },
            dismissButton = { TextButton(onClick = { copying = false }) { Text("Cancel") } },
        )
}

@Composable
internal fun UnsubscribeRow(data: MemberLoad, row: Destination) {
    var ask by remember(row.url) { mutableStateOf(false) }
    TextButton(onClick = { ask = true }) { Text("Unsubscribe") }
    if (ask)
        AlertDialog(
            onDismissRequest = { ask = false },
            title = { Text("Unsubscribe from " + row.title + "?") },
            text = { Text("This changes your website subscriptions.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        ask = false
                        data.send("Unsubscribed") {
                            val op =
                                subscriptionAction(page(row.url))?.takeIf {
                                    it.action == "unsubscribe"
                                } ?: unsupported()
                            changeSubscription(row.url, op)
                            data.v.following.reset()
                        }
                    }
                ) {
                    Text("Unsubscribe")
                }
            },
            dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
        )
}

internal suspend fun MemberClient.changeSubscription(url: String, op: SubscriptionAction) {
    mutate(url, op.action, mapOf(op.field to op.id))
    val check = subscriptionAction(page(url))
    if (check == null || check.id != op.id || check.action == op.action)
        throw SiteError("Couldn’t verify the change. Refresh subscriptions.")
}
