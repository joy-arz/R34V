package dev.r34v.app

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.jsoup.nodes.Document

internal data class WebSaves(
    val favorite: Boolean?,
    val later: Boolean?,
    val playlists: Set<String>,
) {
    fun state(type: String, id: String? = null) =
        when (type) {
            "0" -> favorite
            "1" -> later
            else -> id in playlists
        }
}

internal fun Document.webSaves(): WebSaves {
    fun state(i: Int) =
        when {
            visibleControl(
                "#delete_fav_$i,[data-action=delete_from_favourites][data-fav-type=$i]"
            ) -> true
            visibleControl("#add_fav_$i,[data-action=add_to_favourites][data-fav-type=$i]") -> false
            else -> null
        }
    return WebSaves(
        state(0),
        state(1),
        select("[id^=delete_playlist_]")
            .mapNotNull { el ->
                val id = el.id().removePrefix("delete_playlist_")
                id.takeIf { it.toLongOrNull() != null && visibleControl("#delete_playlist_$it") }
            }
            .toSet(),
    )
}

internal suspend fun MemberClient.updateSave(
    url: String,
    type: String,
    previous: Boolean,
    id: String? = null,
): WebSaves {
    mutate(
        url,
        if (previous) "delete_from_favourites" else "add_to_favourites",
        favoriteFields(url, type, id),
    )
    val current = page(url).webSaves()
    if (current.state(type, id) != !previous)
        throw SiteError("Couldn’t verify this change. Refresh your account lists.")
    return current
}

data class VideoDetails(
    val description: String = "",
    val facts: List<String> = emptyList(),
    val categories: List<Credit> = emptyList(),
    val sources: List<Credit> = emptyList(),
    val moreRelated: Boolean = false,
)

internal fun Document.details(): VideoDetails {
    fun links(selector: String) =
        select(selector)
            .mapNotNull {
                val url = it.absUrl("href")
                val name = it.text().trim()
                if (name.isNotEmpty() && catalogUrl(url)) Credit(name, url) else null
            }
            .distinctBy { it.url }
    val facts =
        select(".vp-meta .item_info,.vp-rating .vp-score,.video-info .date,.video-info .views")
            .map { it.text().trim() }
            .filter(String::isNotBlank)
            .distinct()
    val sources =
        select(".vp-credits a[href^=https],.vp-about a.source[href],.vp-desc a[href^=https]")
            .mapNotNull {
                val uri = runCatching { java.net.URI(it.absUrl("href")) }.getOrNull()
                if (
                    uri?.scheme == "https" &&
                        uri.host != null &&
                        uri.host != SITE_HOST &&
                        uri.userInfo == null
                )
                    Credit(uri.host, uri.toString())
                else null
            }
            .distinctBy { it.url }
    return VideoDetails(
        caption(".vp-desc,.video-info .description,[itemprop=description]").take(12000),
        facts,
        links(
            ".vp-credits a[href*=/categories/],.vp-tags a[href*=/categories/],.video-info a[href*=/categories/]"
        ),
        sources,
        nextMemberPage("Related videos") != null,
    )
}

internal fun shareAddress(url: String, ms: Long): String {
    require(watchPage(url))
    val clean = url.substringBefore('?').substringBefore('#')
    return if (ms >= 1000) clean + "#t=" + ms / 1000 else clean
}

@Composable
internal fun DetailText(info: VideoDetails) {
    val v = LocalLibrary.current
    val ctx = LocalContext.current
    if (info.facts.isNotEmpty()) Label(info.facts.joinToString("  ·  "), 14, Muted)
    if (info.description.isNotBlank())
        Label(info.description, 15, mod = Modifier.padding(vertical = 12.dp))
    if (info.categories.isNotEmpty())
        Strip {
            info.categories.forEach { category ->
                Pill(category.name) {
                    v.showPlayer = false
                    v.go("Category", category.url)
                }
            }
        }
    info.sources.forEach { source ->
        Entry(source.name, icons.Link, "Copy source link") {
            ctx.getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("Source", source.url))
            ctx.note("Source link copied")
        }
    }
}

@Composable
internal fun WatchActions(c: Clip, position: () -> Long, saved: Boolean) {
    val v = LocalLibrary.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = v.member
    val online = v.signedIn && !v.privateSession
    val state = v.saves[c.uri]
    var busy by remember(c.uri) { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf(false) }
    fun go(screen: String) {
        v.showPlayer = false
        v.go(screen, c.uri)
    }
    fun change(type: String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val before =
                    state?.state(type)
                        ?: client.page(c.uri).webSaves().also { v.saves[c.uri] = it }.state(type)
                if (before == null) {
                    go("Account saves")
                    return@launch
                }
                val updated = client.updateSave(c.uri, type, before)
                v.saves[c.uri] = updated
                ctx.note(if (before) "Removed from account" else "Saved to account")
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOut) {
                if (v.member === client) v.clearSession()
                ctx.note("Session expired. Sign in again.")
            } catch (e: Exception) {
                v.saves.remove(c.uri)
                ctx.note(sourceMessage(e))
            } finally {
                busy = false
            }
        }
    }
    fun share(at: Long) {
        val intent =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, shareAddress(c.uri, at))
        runCatching { ctx.startActivity(Intent.createChooser(intent, "Share video")) }
            .onFailure { ctx.note("No sharing app available") }
        sharing = null
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 336.dp
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (online) {
                Tool(
                    if (state?.favorite == true) icons.Favorite else icons.FavoriteBorder,
                    if (state?.favorite == true) "Remove website favorite" else "Website favorite",
                    if (state?.favorite == true) Tint else Paper,
                ) {
                    change("0")
                }
                Tool(
                    icons.Schedule,
                    if (state?.later == true) "Remove from website Watch later"
                    else "Website Watch later",
                    if (state?.later == true) Tint else Paper,
                ) {
                    change("1")
                }
                if (wide)
                    Tool(
                        icons.LibraryMusic,
                        "Account playlists",
                        if (state?.playlists?.isNotEmpty() == true) Tint else Paper,
                    ) {
                        go("Account saves")
                    }
            } else
                Tool(
                    if (saved) icons.Bookmark else icons.BookmarkBorder,
                    "Save on device",
                    if (saved) Tint else Paper,
                ) {
                    v.dialog = Page("Save", c.id)
                }
            Tool(icons.ChatBubbleOutline, "Comments") { go("Comments") }
            Tool(icons.Download, "Download") { v.dialog = Page("Download", c.id) }
            Tool(icons.Share, "Share video") {
                val at = position()
                if (at >= 1000) sharing = at else share(0)
            }
            Box {
                Tool(icons.MoreHoriz, "More actions") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    fun close() {
                        menu = false
                    }
                    @Composable
                    fun action(title: String, run: () -> Unit) {
                        DropdownMenuItem(
                            text = { Text(title) },
                            onClick = {
                                close()
                                run()
                            },
                        )
                    }
                    if (online && !wide) action("Account playlists") { go("Account saves") }
                    if (online)
                        action(if (saved) "Device lists · Saved" else "Save on device") {
                            v.dialog = Page("Save", c.id)
                        }
                    else if (!v.privateSession)
                        action("Sign in for account saves") {
                            v.showPlayer = false
                            v.go("Sign in")
                        }
                    action("Bookmark this moment") {
                        v.mark(c, position())
                        ctx.note("Moment saved")
                    }
                    action(if (c.id in v.ids("Queue")) "Remove from queue" else "Add to queue") {
                        v.toggle("Queue", c.id)
                    }
                    action("Playback settings") {
                        v.qualityPosition = position()
                        v.dialog = Page("Playback", c.id)
                    }
                    action("Hide video on device") { v.hideVideo(c) }
                    if (!v.privateSession) action("Report video") { go("Report video") }
                }
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
    sharing?.let { at ->
        AlertDialog(
            onDismissRequest = { sharing = null },
            title = { Text("Share video") },
            confirmButton = { TextButton(onClick = { share(at) }) { Text("From " + clock(at)) } },
            dismissButton = { TextButton(onClick = { share(0) }) { Text("From start") } },
        )
    }
}
