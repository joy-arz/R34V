package dev.r34v.app

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
internal fun DownloadFolder() {
    val ctx = LocalContext.current
    var tree by remember { mutableStateOf(ctx.prefs().getString("downloadTree", "").orEmpty()) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            (ctx as? MainActivity)?.picking = false
            if (uri != null)
                runCatching {
                        ctx.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                        tree = uri.toString()
                        ctx.prefs().edit().putString("downloadTree", tree).apply()
                    }
                    .onFailure { ctx.note("Choose a folder with read and write access.") }
        }
    Entry(
        "Download folder",
        icons.Folder,
        if (tree.isEmpty()) "App-private storage"
        else DocumentsContract.getTreeDocumentId(Uri.parse(tree)),
    ) {
        (ctx as? MainActivity)?.picking = true
        picker.launch(null)
    }
    if (tree.isNotEmpty()) {
        Label(
            "New downloads will be visible to other apps in this folder. Removing a download deletes its file there.",
            14,
            Muted,
        )
        Pill("Use app-private storage") {
            tree = ""
            ctx.prefs().edit().remove("downloadTree").apply()
        }
    }
}

@Composable
internal fun BatchEntry(clips: List<Clip>, compact: Boolean = false) {
    val v = LocalLibrary.current
    val saved = LocalTransfers.current
    if (clips.none { it.id !in saved && (it.site && watchPage(it.uri) || !it.site) }) return
    TextButton(
        onClick = {
            v.batchClips =
                clips
                    .map(v::card)
                    .filter {
                        it.id !in saved &&
                            (!it.site || watchPage(it.uri)) &&
                            !v.muted(it) &&
                            !v.needsCheck(it)
                    }
                    .distinctBy { it.id }
            v.go("Batch download")
        }
    ) {
        Icon(
            if (compact) icons.Checklist else icons.Download,
            if (compact) "Select videos to download" else null,
        )
        if (!compact) Text("  Select videos to download")
    }
}

@Composable
internal fun BatchScreen(v: Library) {
    val list = v.batchClips
    val ids = remember { mutableStateListOf<String>() }
    val db = Downloads.get(LocalContext.current)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Label(
            "Only select videos you have permission to save. Each transfer uses the closest available quality to " +
                v.quality +
                "p.",
            14,
            Muted,
        )
        Section("Selected · " + ids.size, if (ids.isEmpty()) "Select all" else "Clear") {
            if (ids.isEmpty()) ids.addAll(list.map { it.id }) else ids.clear()
        }
        LazyColumn(Modifier.weight(1f)) {
            items(list, key = { it.id }) { c ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { if (!ids.remove(c.id)) ids.add(c.id) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    Checkbox(c.id in ids, null)
                    Cover(
                        c,
                        Modifier.padding(horizontal = 10.dp).width(100.dp).aspectRatio(16f / 9f),
                    )
                    Label(c.title, 14, lines = 3)
                }
            }
        }
        Primary("Download selected", ids.isNotEmpty()) {
            if (ids.isNotEmpty()) {
                for (c in list.filter { it.id in ids }) {
                    v.keep(c)
                    db.start(
                        c,
                        v.quality,
                        memberOnly = c.site && v.signedIn && !v.privateSession,
                        owner = v.member.owner,
                    )
                }
                v.batchClips = emptyList()
                v.stack.removeAt(v.stack.lastIndex)
                v.go("Downloads")
            }
        }
    }
}
