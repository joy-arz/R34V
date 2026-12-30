package dev.r34v.app

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*

@Composable
fun Dialogs(page: Page) {
    val v = LocalLibrary.current
    val ctx = LocalActivity.current as MainActivity
    val db = Downloads.get(ctx)
    val scope = rememberCoroutineScope()
    val key = page.key
    val c = v.find(key)
    val close = { v.dialog = null }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            ctx.picking = false
            if (uri != null)
                scope.launch {
                    runCatching {
                            val info =
                                withContext(Dispatchers.IO) {
                                    val resolver = ctx.contentResolver
                                    resolver.takePersistableUriPermission(
                                        uri,
                                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                    )
                                    val name =
                                        resolver
                                            .query(
                                                uri,
                                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                                null,
                                                null,
                                                null,
                                            )
                                            ?.use {
                                                if (it.moveToFirst()) it.getString(0) else null
                                            } ?: "My video"
                                    val probe = MediaMetadataRetriever()
                                    val duration =
                                        try {
                                            probe.setDataSource(ctx, uri)
                                            require(
                                                probe.extractMetadata(
                                                    MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO
                                                ) == "yes"
                                            )
                                            probe
                                                .extractMetadata(
                                                    MediaMetadataRetriever.METADATA_KEY_DURATION
                                                )
                                                ?.toLongOrNull() ?: 0L
                                        } finally {
                                            probe.release()
                                        }
                                    name to (duration / 1000).toInt()
                                }
                            if (v.userClips.none { it.uri == uri.toString() })
                                v.add(info.first, uri.toString(), "Local", info.second)
                            v.includes = emptySet()
                            v.excludes = emptySet()
                            v.query = ""
                            v.sort = "Newest"
                            v.chooseSource(false)
                            v.tab("Home")
                        }
                        .onFailure { ctx.note("Could not read that video. Try a local MP4.") }
                }
        }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var text by remember { mutableStateOf(if (page.screen == "Add link") v.shared else "") }
    var name by remember { mutableStateOf(c?.title.orEmpty()) }
    var tags by remember { mutableStateOf(c?.tags?.joinToString(", ").orEmpty()) }
    var error by remember { mutableStateOf("") }
    var q by remember { mutableIntStateOf(sampleQuality(v.quality)) }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(16.dp).heightIn(max = 680.dp),
            shape = Shape12,
            color = Ink,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(page.screen, 21, bold = true, mod = Modifier.weight(1f))
                    Tool(icons.Close, "Dismiss", action = close)
                }
                when (page.screen) {
                    "Add" -> {
                        Entry("Choose a video", icons.VideoFile, "From this device") {
                            ctx.picking = true
                            picker.launch(arrayOf("video/*"))
                        }
                        Entry("Add link", icons.AddLink, "Direct video or website bookmark") {
                            v.shared = ""
                            v.dialog = Page("Add link")
                        }
                        Entry("Browse Rule34Video", icons.Language) { v.go("Website") }
                    }
                    "Add link" -> {
                        Label(
                            "Add a direct HTTPS video you have permission to play or save. Rule34Video watch links open in the built-in player.",
                            15,
                            Muted,
                        )
                        OutlinedTextField(
                            text,
                            { text = it.take(4000) },
                            Modifier.fillMaxWidth(),
                            label = { Text("HTTPS link") },
                            maxLines = 3,
                        )
                        OutlinedTextField(
                            name,
                            { name = it.take(120) },
                            Modifier.fillMaxWidth(),
                            label = { Text("Title") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            tags,
                            { tags = it.take(250) },
                            Modifier.fillMaxWidth(),
                            label = { Text("Tags, separated by commas") },
                            singleLine = true,
                        )
                        Primary(
                            if (linkType(text.trim()) == LinkType.Site) "Save website bookmark"
                            else "Add video"
                        ) {
                            val u = text.trim()
                            when {
                                linkType(u) == LinkType.Invalid ->
                                    error = "Enter a valid HTTPS link."
                                v.userClips.any { it.uri == u } ->
                                    error = "Already in your library."
                                else -> {
                                    v.add(name.trim(), u, tags)
                                    v.shared = ""
                                    v.query = ""
                                    v.includes = emptySet()
                                    v.excludes = emptySet()
                                    v.sort = "Newest"
                                    v.chooseSource(false)
                                    v.tab("Home")
                                }
                            }
                        }
                    }
                    "Website" -> {
                        if (routeOf(key) != null || watchPage(key) || catalogUrl(key))
                            Primary("Open in R34V") {
                                close()
                                v.openSite(key)
                            }
                        else Label("This address is not supported in R34V.", 15, Muted)
                    }
                    "Filters" -> {
                        var include by remember { mutableStateOf(v.includes) }
                        var exclude by remember { mutableStateOf(v.excludes) }
                        Label(
                            "Choose a tag to include it. Tap again to exclude it, then again to clear.",
                            14,
                            Muted,
                        )
                        v.tags.forEach { t ->
                            val state =
                                when (t) {
                                    in include -> "Include"
                                    in exclude -> "Exclude"
                                    else -> "Any"
                                }
                            Entry(
                                t,
                                when (t) {
                                    in include -> icons.AddCircle
                                    in exclude -> icons.RemoveCircle
                                    else ->
                                        androidx.compose.material.icons.Icons.AutoMirrored.Rounded
                                            .Label
                                },
                                value = state,
                            ) {
                                when (t) {
                                    in include -> {
                                        include -= t
                                        exclude += t
                                    }
                                    in exclude -> exclude -= t
                                    else -> include += t
                                }
                            }
                        }
                        Primary(
                            "Show " +
                                v.catalog.count {
                                    matchesQuery(it.terms, v.query, include, exclude)
                                } +
                                " results"
                        ) {
                            v.includes = include
                            v.excludes = exclude
                            close()
                        }
                        Primary("Clear tags", false) {
                            include = emptySet()
                            exclude = emptySet()
                        }
                    }
                    "Edit video" ->
                        if (c != null) {
                            OutlinedTextField(
                                name,
                                { name = it.take(120) },
                                Modifier.fillMaxWidth(),
                                label = { Text("Title") },
                                singleLine = true,
                            )
                            OutlinedTextField(
                                tags,
                                { tags = it.take(250) },
                                Modifier.fillMaxWidth(),
                                label = { Text("Tags, separated by commas") },
                            )
                            Primary("Save changes") {
                                if (name.isBlank()) error = "Enter a title."
                                else {
                                    v.edit(c, name, tags)
                                    close()
                                }
                            }
                        }
                    "New playlist" -> {
                        OutlinedTextField(
                            text,
                            { text = it.take(64) },
                            Modifier.fillMaxWidth(),
                            label = { Text("Playlist name") },
                            singleLine = true,
                        )
                        Label("Private · On this device", 14, Muted)
                        Primary("Create playlist") {
                            when {
                                text.isBlank() -> error = "Enter a name."
                                v.lists.keys.any { it.equals("playlist:" + text.trim(), true) } ->
                                    error = "That playlist already exists."
                                else -> {
                                    v.playlist(text.trim(), c?.id)
                                    close()
                                }
                            }
                        }
                    }
                    "Delete playlist",
                    "Clear history",
                    "Remove download",
                    "Remove video" -> {
                        Label(
                            when (page.screen) {
                                "Clear history" ->
                                    "Remove all viewing history and resume positions?"
                                "Remove video" ->
                                    "Remove this entry and its offline copy from R34V? The original stays where it is."
                                "Remove download" ->
                                    "Remove the offline copy and stop any transfer? Your library entry stays."
                                else -> "Delete this playlist? Videos will remain in your library."
                            }
                        )
                        Primary("Confirm") {
                            when (page.screen) {
                                "Clear history" -> v.clearHistory()
                                "Remove video" ->
                                    if (c != null) {
                                        if (v.current?.id == key) {
                                            v.stopPlayback()
                                            v.showPlayer = false
                                        }
                                        db.remove(c.id)
                                        v.forget(c)
                                        if (c.uri.startsWith("content://"))
                                            runCatching {
                                                ctx.contentResolver.releasePersistableUriPermission(
                                                    Uri.parse(c.uri),
                                                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                                                )
                                            }
                                    }
                                "Remove download" -> {
                                    if (v.current?.id == key) {
                                        v.stopPlayback()
                                        v.showPlayer = false
                                    }
                                    db.remove(key)
                                }
                                else -> {
                                    v.removeList(key)
                                    v.tab("Library")
                                }
                            }
                            close()
                        }
                        Primary("Cancel", false, close)
                    }
                    "Playback" -> {
                        val current = v.current
                        val info = v.playingInfo
                        if (current != null && info != null && info.streams.size > 1) {
                            Label("Quality", 16, bold = true)
                            Strip {
                                info.streams.forEach { choice ->
                                    Pill(choice.label, choice == v.stream) {
                                        v.begin(current, v.qualityPosition, info, choice)
                                    }
                                }
                            }
                        }
                        Label("Playback speed", 16, bold = true)
                        Strip {
                            listOf(.5f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
                                Pill("$s×", v.speed == s) {
                                    v.speed = s
                                    v.storePreferences()
                                }
                            }
                        }
                        Preference("Loop video")
                        Preference("Autoplay queue")
                    }
                    else ->
                        if (c != null) {
                            Label(c.title, 16, bold = true)
                            if (v.privateSession)
                                Label("Explicit saves persist after this session.", 14, Tint)
                            when (page.screen) {
                                "Save" -> {
                                    (listOf("Favourites", "Watch later") +
                                            v.lists.keys.filter { it.startsWith("playlist:") })
                                        .forEach { k ->
                                            Entry(
                                                k.removePrefix("playlist:"),
                                                if (key in v.ids(k)) icons.CheckBox
                                                else icons.CheckBoxOutlineBlank,
                                            ) {
                                                v.toggle(k, key)
                                            }
                                        }
                                    Entry("New playlist", icons.Add) {
                                        v.dialog = Page("New playlist", key)
                                    }
                                    Primary("Done", action = close)
                                }
                                "Opening video" -> SiteAction(c, false) { _, _ -> }
                                "Download" -> {
                                    val existing = LocalTransfers.current[key]
                                    if (existing != null) {
                                        Label(existing.phase.name + " · " + bytes(existing.done))
                                        Primary("Manage downloads") {
                                            v.showPlayer = false
                                            v.go("Downloads")
                                        }
                                    } else if (c.site) {
                                        SiteAction(c, true) { choice, cover ->
                                            if (
                                                android.os.Build.VERSION.SDK_INT >= 33 &&
                                                    ctx.checkSelfPermission(
                                                        android.Manifest.permission
                                                            .POST_NOTIFICATIONS
                                                    ) !=
                                                        android.content.pm.PackageManager
                                                            .PERMISSION_GRANTED
                                            )
                                                notify.launch(
                                                    android.Manifest.permission.POST_NOTIFICATIONS
                                                )
                                            v.keep(c.copy(thumbnail = cover))
                                            db.start(
                                                c,
                                                choice.height,
                                                choice.url,
                                                v.signedIn && !v.privateSession,
                                                owner = v.member.owner,
                                            )
                                            v.showPlayer = false
                                            v.go("Downloads")
                                        }
                                    } else {
                                        if (c.sample) {
                                            Label(
                                                "Save a copy of this bundled sample reel.",
                                                14,
                                                Muted,
                                            )
                                            listOf(720, 360).forEach { res ->
                                                val size =
                                                    remember(res) {
                                                        ctx.assets
                                                            .open(
                                                                c.source(res)
                                                                    .substringAfter("asset:///")
                                                            )
                                                            .use { it.available().toLong() }
                                                    }
                                                Entry(
                                                    "${res}p",
                                                    if (q == res) icons.RadioButtonChecked
                                                    else icons.RadioButtonUnchecked,
                                                    value = bytes(size),
                                                ) {
                                                    q = res
                                                }
                                            }
                                        } else
                                            Label(
                                                "Original quality · Uses your selected download folder. Save only videos you have permission to keep.",
                                                15,
                                                Muted,
                                            )
                                        if (c.remote) Preference("Wi-Fi only")
                                        Primary("Download") {
                                            if (
                                                android.os.Build.VERSION.SDK_INT >= 33 &&
                                                    ctx.checkSelfPermission(
                                                        android.Manifest.permission
                                                            .POST_NOTIFICATIONS
                                                    ) !=
                                                        android.content.pm.PackageManager
                                                            .PERMISSION_GRANTED
                                            )
                                                notify.launch(
                                                    android.Manifest.permission.POST_NOTIFICATIONS
                                                )
                                            db.start(c, q)
                                            v.showPlayer = false
                                            v.go("Downloads")
                                        }
                                    }
                                }
                                else -> {
                                    if (watchPage(c.uri)) {
                                        Entry(
                                            "Hide this video",
                                            icons.VisibilityOff,
                                            "On this device",
                                        ) {
                                            v.hideVideo(c)
                                        }
                                        if (!v.privateSession)
                                            Entry("Report video", icons.Flag) {
                                                v.showPlayer = false
                                                v.go("Report video", c.uri)
                                            }
                                        Entry("Comments", icons.ChatBubbleOutline) {
                                            v.showPlayer = false
                                            v.go("Comments", c.uri)
                                        }
                                        Entry(
                                            "Account saves",
                                            icons.FavoriteBorder,
                                            "Online favorites and playlists",
                                        ) {
                                            v.showPlayer = false
                                            v.go("Account saves", c.uri)
                                        }
                                    }
                                    Entry("Save to device list", icons.BookmarkBorder) {
                                        v.dialog = Page("Save", key)
                                    }
                                    if (!c.site || watchPage(c.uri)) {
                                        Entry("Download", icons.Download) {
                                            v.dialog = Page("Download", key)
                                        }
                                        Entry(
                                            if (key in v.ids("Queue")) "Remove from queue"
                                            else "Add to queue",
                                            icons.QueuePlayNext,
                                        ) {
                                            v.save(
                                                "Queue",
                                                if (key in v.ids("Queue")) v.ids("Queue") - key
                                                else v.ids("Queue") + key,
                                            )
                                            close()
                                        }
                                    }
                                    if (watchPage(c.uri)) {
                                        LoadCredits(c)
                                        CreditRows(c)
                                    } else
                                        Entry("View source", icons.Person, c.author) {
                                            v.showPlayer = false
                                            v.go("Creator", c.author)
                                        }
                                    if (!c.sample && v.userClips.any { it.id == c.id })
                                        Entry("Edit title and tags", icons.Edit) {
                                            v.dialog = Page("Edit video", key)
                                        }
                                    if (!c.sample && v.userClips.any { it.id == c.id })
                                        Entry("Remove video", icons.DeleteOutline) {
                                            v.dialog = Page("Remove video", key)
                                        }
                                    Entry("Quick hide", icons.VisibilityOff) { v.hide() }
                                }
                            }
                        }
                }
                if (error.isNotBlank()) Label(error, 14, Tint)
            }
        }
    }
}
