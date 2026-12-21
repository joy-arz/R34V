package dev.r34v.app

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private fun Context.shareList(text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    runCatching { startActivity(Intent.createChooser(send, "Share playlist")) }
        .onFailure { note("No sharing app available.") }
}

@Composable
internal fun DeviceListOptions(key: String, entries: List<Clip>) {
    val v = LocalLibrary.current
    val ctx = LocalContext.current
    var edit by remember { mutableStateOf(false) }
    var name by remember(key) { mutableStateOf(key.substringAfter(':')) }
    Strip {
        Pill("Rename", image = icons.Edit) { edit = true }
        if (entries.any { watchPage(it.uri) })
            Pill("Share video links", image = icons.Share) {
                ctx.shareList(
                    entries
                        .filter { watchPage(it.uri) }
                        .joinToString("\n") { it.uri.substringBefore('?').substringBefore('#') }
                )
            }
    }
    if (edit) {
        MemberField("New title", name) { name = it.take(100) }
        Strip {
            Pill("Save", true) {
                val updated = "playlist:" + name.trim()
                if (name.isBlank() || v.lists.containsKey(updated))
                    ctx.note("Choose a different playlist title.")
                else {
                    v.save(updated, v.ids(key))
                    v.removeList(key)
                    v.stack[v.stack.lastIndex] = Page("Playlist", updated)
                }
            }
            Pill("Cancel") { edit = false }
        }
    }
}

internal fun playlistAddress(doc: Document, id: String): String? =
    doc.select("a[href*=/playlists/],link[rel=canonical]")
        .map { it.absUrl("href").substringBefore('?') }
        .firstOrNull { it.startsWith(site("playlists/$id/")) }

@Composable
internal fun OnlineListOptions(data: MemberLoad, doc: Document) {
    val ctx = LocalContext.current
    val url = data.page.key
    val id =
        url.toHttpUrl()
            .pathSegments
            .filter { it.isNotEmpty() }
            .getOrNull(if (url.startsWith(site("my/"))) 2 else 1) ?: return
    if (id.toLongOrNull() == null) return
    val own = url.startsWith(site("my/playlists/"))
    val share = if (own) playlistAddress(doc, id) else url
    var confirm by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val form = doc.selectFirst("form:has(input[name=title]):has([name=is_private])")
    val editor =
        doc.select("a[href*=/edit-playlist/]")
            .map { it.absUrl("href") }
            .firstOrNull { it.startsWith(site("edit-playlist/$id/")) }
    Column {
        Section(
            doc.caption(".ma-hero__id h1,.ma-card__h h1,.main-container h1").ifBlank { "Playlist" }
        )
        Strip {
            if (!own) WebsiteSubscription(data, doc)
            if (share != null) Pill("Share link", image = icons.Share) { ctx.shareList(share) }
            if (own) {
                Pill("Edit", image = icons.Edit) { editing = !editing }
                Pill("Delete", image = icons.DeleteOutline) { confirm = true }
            }
        }
        if (confirm) {
            Label(
                "Delete this online playlist? This cannot be undone. Videos will remain on the site.",
                15,
            )
            Strip {
                Pill("Delete playlist", true) {
                    data.send("Playlist deleted", true) {
                        mutate(site("my/playlists/"), "delete_playlists", mapOf("delete[]" to id))
                    }
                }
                Pill("Cancel") { confirm = false }
            }
        }
        if (editing) {
            var details by remember { mutableStateOf<Element?>(form) }
            var message by remember { mutableStateOf("Loading playlist…") }
            LaunchedEffect(doc) {
                try {
                    if (details == null) {
                        val source =
                            editor
                                ?: data.client
                                    .page(site("my/playlists/"))
                                    .select("a[href*=/edit-playlist/]")
                                    .map { it.absUrl("href") }
                                    .firstOrNull { it.startsWith(site("edit-playlist/$id/")) }
                        if (source != null)
                            details =
                                data.client
                                    .page(source)
                                    .selectFirst(
                                        "form:has(input[name=title]):has([name=is_private])"
                                    )
                    }
                    if (details == null)
                        message = "The site hasn’t offered editing for this playlist."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = sourceMessage(e)
                }
            }
            val f = details
            if (f == null) Label(message, 14, Muted)
            else {
                var title by remember(f) { mutableStateOf(f.field("title")) }
                var description by
                    remember(f) { mutableStateOf(f.caption("textarea[name=description]")) }
                var hidden by
                    remember(f) {
                        mutableStateOf(
                            f.selectFirst(
                                    "[name=is_private][checked],select[name=is_private] option[selected]"
                                )
                                ?.attr("value") != "0"
                        )
                    }
                MemberField("Playlist title", title) { title = it.take(150) }
                MemberField("Description", description, multi = true) { description = it }
                SwitchRow("Private playlist", hidden) { hidden = it }
                Primary(
                    if (hidden) "Save private playlist" else "Publish playlist",
                    title.isNotBlank(),
                ) {
                    if (title.isNotBlank())
                        data.send("Playlist updated") {
                            if (
                                f.field("action") !in
                                    setOf(
                                        "change_complete",
                                        "edit_complete",
                                        "update_playlist",
                                        "change_playlist",
                                    )
                            )
                                unsupported()
                            submit(
                                f,
                                mapOf(
                                    "title" to title.trim(),
                                    "description" to description,
                                    "is_private" to if (hidden) "1" else "0",
                                    "playlist_id" to id,
                                ),
                            )
                        }
                }
            }
        }
    }
}

@Composable
internal fun MoveClip(data: MemberLoad, clip: Clip) {
    var moving by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf("") }
    val id =
        data.page.key.toHttpUrl().pathSegments.getOrNull(2)?.takeIf { it.toLongOrNull() != null }
            ?: return
    TextButton(onClick = { moving = !moving }) { Text("Move") }
    if (moving) {
        MemberField("Position", target) { target = it.filter(Char::isDigit).take(6) }
        val index = target.toIntOrNull() ?: 0
        Pill("Move to position", index > 0) {
            if (index > 0)
                data.send("Playlist reordered") {
                    moveItem(id, siteId(clip.uri)!!.removePrefix("r34v-"), index)
                }
        }
    }
}
