package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun Strip(body: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = body,
    )
}

@Composable
fun SearchBox() {
    val v = LocalLibrary.current
    OutlinedTextField(
        v.query,
        { v.query = it },
        Modifier.fillMaxWidth().padding(bottom = 12.dp),
        singleLine = true,
        placeholder = { Label("Videos, tags or artists", 15, Muted) },
        shape = Shape12,
        leadingIcon = { Icon(icons.Search, null) },
        trailingIcon = {
            if (v.query.isNotBlank()) Tool(icons.Clear, "Clear query") { v.query = "" }
        },
    )
}

@Composable
fun Controls() {
    val v = LocalLibrary.current
    val active = v.includes.isNotEmpty() || v.excludes.isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    val options = listOf("For you", "Newest", "Longest", "A–Z", "Random")
    fun select(sort: String) {
        menu = false
        v.sort = sort
        if (sort == "Random") v.randomOrder = v.catalog.map { it.id }.shuffled()
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        val room = (maxWidth.value - 112) / LocalDensity.current.fontScale
        val slots =
            when {
                room >= 224 -> 3
                room >= 148 -> 2
                else -> 1
            }
        val visible = options.take(slots).toMutableList()
        if (v.sort !in visible) visible[slots - 1] = v.sort
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.semantics { contentDescription = "Filter videos" }) {
                Pill(
                    if (active) (v.includes.size + v.excludes.size).toString() else "",
                    active,
                    icons.Tune,
                ) {
                    v.dialog = Page("Filters")
                }
            }
            visible.forEach { word ->
                val current = word == v.sort
                Box(
                    Modifier.weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { selected = current }
                        .clickable { select(word) },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .background(if (current) Red else Panel, Shape12)
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Label(word, 14, if (current) Color.Black else Paper, true)
                    }
                }
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
                    Box(
                        Modifier.size(40.dp).background(Panel, Shape12),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icons.KeyboardArrowDown, "All sort options", tint = Paper)
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    options.forEach { word ->
                        DropdownMenuItem(
                            text = { Label(word) },
                            trailingIcon = {
                                if (v.sort == word) Icon(icons.Check, null, tint = Tint)
                            },
                            onClick = { select(word) },
                        )
                    }
                }
            }
        }
    }
    if (active || v.query.isNotEmpty())
        Strip {
            Pill("Clear", image = icons.Close) {
                v.includes = emptySet()
                v.excludes = emptySet()
                v.query = ""
            }
            if (v.query.isNotBlank()) Pill(v.query) { v.go("Search") }
            v.includes.forEach { tag -> Pill("+$tag") { v.includes -= tag } }
            v.excludes.forEach { tag -> Pill("−$tag") { v.excludes -= tag } }
            if (!v.privateSession)
                Pill("Save search", image = icons.BookmarkAdd) {
                    v.saveSearch()
                    v.go("Saved searches")
                }
        }
}

@Composable
fun NoItems(text: String, action: String, click: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Label(text, 16, Muted)
        Primary(action, false, click)
    }
}

@Composable
fun ResumeStrip() {
    val v = LocalLibrary.current
    val recent = v.clips("History").filter { (v.positions[it.id] ?: 0) > 0 }
    if (v.privateSession || !v.enabled("Watch history") || recent.isEmpty()) return
    Section("Continue watching", "See all") { v.go("History") }
    Strip {
        recent.forEach { c ->
            val pos = v.positions[c.id] ?: 0
            Column(Modifier.width(172.dp).clickable { v.play(c) }) {
                Cover(
                    c,
                    Modifier.fillMaxWidth().aspectRatio(16 / 9f),
                    progress = if (c.seconds > 0) pos / (c.seconds * 1000f) else 0f,
                )
                Label(c.title, 15, bold = true, lines = 1, mod = Modifier.padding(top = 6.dp))
                Label("Resume at " + clock(pos), 13, Muted)
            }
        }
    }
}

private fun LazyListScope.videos(clips: List<Clip>, small: Boolean = true) {
    items(clips, key = { it.id }) { CardVideo(it, small) }
}

fun LazyListScope.content(page: Page, v: Library, db: Downloads, batch: List<Clip>, total: Int) {
    val screen = page.screen
    val key = page.key
    when (screen) {
        "Home",
        "Search" -> {
            if (screen == "Search") item { SearchBox() }
            item { Controls() }
            val results = batch
            if (results.isEmpty())
                item {
                    if (v.catalog.isEmpty())
                        NoItems(
                            "Add a video you own or bookmark a website page.",
                            "Add to library",
                        ) {
                            v.dialog = Page("Add")
                        }
                    else
                        NoItems("No videos match this search.", "Clear all filters") {
                            v.includes = emptySet()
                            v.excludes = emptySet()
                            v.query = ""
                        }
                }
            videos(results, false)
        }
        "Explore" -> {
            item {
                Primary("Search my videos", false) {
                    v.chooseSource(false)
                    v.go("Search")
                }
                Section("Browse tags", "All tags") { v.go("Tags") }
                Strip { v.tags.forEach { Pill(it) { v.go("Tag", it) } } }
                Entry("Artists & sources", icons.Palette) { v.go("Artists") }
                Entry("Saved searches", icons.Bookmarks) { v.go("Saved searches") }
                Entry("Community", icons.People, "Members and top contributors") {
                    v.go("Community")
                }
                Entry("Rule34Video", icons.Language, "Website directories and community") {
                    v.go("Website")
                }
                Section("Recently added")
                if (batch.isEmpty())
                    NoItems("No videos in your library yet.", "Explore live videos") {
                        v.chooseExplore(true)
                    }
            }
            videos(batch, false)
        }
        "Website" -> {
            item {
                Label("Browse Rule34Video, manage your account and read site policies.", 15, Muted)
            }
            items(
                listOf(
                    "Newest videos" to "",
                    "For you" to "for-you/",
                    "Tag dictionary" to "tags/",
                    "Compare tags" to "tags/compare/",
                    "Categories" to "categories/",
                    "Top artists" to "top-model/",
                    "Top characters" to "top-characters/",
                    "Community" to "members/",
                    "Top contributors" to "review/leaderboard/",
                    "Public playlists" to "playlists/",
                    "Member library" to "login-required/",
                    "Sign in" to "login/",
                    "Create account" to "signup/",
                    "Terms & privacy" to "terms/",
                    "Report copyright infringement" to "dmca/",
                )
            ) { (title, path) ->
                Entry(title, icons.Language) { v.openSite(site(path)) }
            }
        }
        "Tags",
        "Artists" -> {
            val tags = screen == "Tags"
            val list =
                if (tags) v.tags
                else
                    v.catalog.flatMap { it.creators }.filter { it.isNotBlank() }.distinct().sorted()
            items(list) { word ->
                Entry(
                    word,
                    if (tags) icons.Tag else icons.AccountCircle,
                    value = v.catalog.count { word in it.terms }.toString(),
                ) {
                    v.go(if (tags) "Tag" else "Creator", word)
                }
            }
            item {
                Entry("Browse website directory", icons.Public) {
                    v.openSite(site(if (tags) "tags/" else "top-model/"))
                }
            }
        }
        "Creator",
        "Tag" -> {
            val found = batch
            item {
                Label(key, 25, bold = true)
                Label("${total} videos in your library", 14, Muted)
                Strip {
                    Pill(
                        if (key in v.ids("Following")) "Remove local follow"
                        else "Follow local name",
                        key !in v.ids("Following"),
                    ) {
                        v.toggle("Following", key)
                    }
                    Pill(if (key in v.ids("Muted")) "Unmute" else "Mute") { v.toggle("Muted", key) }
                    if (screen == "Tag")
                        Pill("Filter") {
                            v.chooseSource(false)
                            v.includes = setOf(key)
                            v.excludes = emptySet()
                            v.query = ""
                            v.tab("Home")
                        }
                }
            }
            videos(found)
        }
        "Library" -> {
            item {
                Section("Rule34Video account")
                when {
                    v.restoring -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    v.privateSession ->
                        Label("Account lists are hidden during private sessions.", 14, Muted)
                    !v.signedIn ->
                        Entry("Sign in", icons.Person, "Online favorites, playlists and history") {
                            v.go("Sign in")
                        }
                    else ->
                        Strip {
                            Pill("Favorites") { v.go("Favorites") }
                            Pill("Watch later") { v.go("Watch later online") }
                            Pill("Playlists") { v.go("My playlists") }
                            Pill("History") { v.go("Website history") }
                            Pill("Subscriptions") { v.go("Subscriptions") }
                        }
                }
                Section("On this device")
                ResumeStrip()
                if (v.catalog.isEmpty())
                    Entry("Add a video or link", icons.AddCircleOutline) { v.dialog = Page("Add") }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Panel)
                Entry(
                    "Favourites",
                    icons.FavoriteBorder,
                    value = v.clips("Favourites").size.toString(),
                ) {
                    v.go("Favourites")
                }
                Entry(
                    "Watch later",
                    icons.Schedule,
                    value = v.clips("Watch later").size.toString(),
                ) {
                    v.go("Watch later")
                }
                Entry("History", icons.History) { v.go("History") }
                Entry(
                    "Downloads",
                    icons.Download,
                    value =
                        LocalTransfers.current.values.count { it.phase == Phase.Ready }.toString(),
                ) {
                    v.go("Downloads")
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = Panel)
                Section("Playlists", "+ New") { v.dialog = Page("New playlist") }
            }
            items(v.lists.keys.filter { it.startsWith("playlist:") }.sorted()) { k ->
                Entry(
                    k.substringAfter(':'),
                    androidx.compose.material.icons.Icons.AutoMirrored.Rounded.PlaylistPlay,
                    value = v.clips(k).size.toString(),
                ) {
                    v.go("Playlist", k)
                }
            }
            item {
                Entry(
                    "Queue",
                    androidx.compose.material.icons.Icons.AutoMirrored.Rounded.QueueMusic,
                    value = v.clips("Queue").size.toString(),
                ) {
                    v.go("Queue")
                }
                Entry("Bookmarks", icons.Bookmarks) { v.go("Bookmarks") }
                Entry(
                    "Saved searches",
                    androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ManageSearch,
                ) {
                    v.go("Saved searches")
                }
                Entry("Account", icons.Person, "Profile and community") { v.go("Account") }
                Entry("Website links", icons.Link) { v.go("Website links") }
                Entry("Settings", icons.Settings) { v.go("Settings") }
            }
        }
        "Saved searches" -> {
            if (v.ids("Searches").isEmpty())
                item {
                    NoItems("Save a query or filters from Search.", "Search") { v.go("Search") }
                }
            items(v.ids("Searches"), key = { it }) { raw -> SavedSearchRow(raw, v) }
        }
        "Settings" ->
            item {
                Entry("Privacy & safety", icons.Shield) { v.go("Privacy & safety") }
                Entry("Storage & network", icons.Storage) { v.go("Storage & network") }
                Entry("Account", icons.Person) { v.go("Account") }
                Entry("Diagnostics", icons.BugReport, Diagnostics.status) { v.go("Diagnostics") }
                Entry("Connection", icons.Wifi, "Test the site and sign-in form") {
                    v.go("Connection")
                }
                Entry(
                    "Updates",
                    icons.SystemUpdate,
                    db.app
                        .prefs()
                        .getString("latestRelease", null)
                        ?.takeIf { newer(it, BuildConfig.VERSION_NAME) }
                        ?.let { "Version " + it + " available" } ?: "GitHub releases",
                ) {
                    v.go("Updates")
                }
                Entry("Website & support", icons.Language) { v.go("Website") }
                Section("Playback")
                Preference("Resume playback", "Uses watch history when enabled")
                Preference("Autoplay queue")
                Preference("Loop video")
                Section("Appearance")
                Preference("OLED black")
                if (BuildConfig.DEBUG)
                    Preference("Sample reels", "Illustrated slideshows stored in the app")
                Section("About R34V")
                Label(
                    "Independent Android client · ${BuildConfig.VERSION_NAME}\nFigtree by the Figtree Project Authors, SIL OFL 1.1. Public videos use the native Rule34Video source.",
                    14,
                    Muted,
                )
            }
        "Privacy & safety" ->
            item {
                Preference(
                    "Blur artwork",
                    "Hide covers and avatars. Hidden online covers are not requested.",
                )
                SwitchRow(
                    "Private session",
                    v.privateSession,
                    "Pause local history. Explicit saves and downloads persist.",
                ) {
                    v.privateMode(it)
                }
                Preference("Watch history")
                Preference("Secure screen", "Block screenshots and hide recent app previews")
                val lock =
                    LocalContext.current.getSystemService(android.app.KeyguardManager::class.java)
                SwitchRow(
                    "Require unlock",
                    v.enabled("Require unlock"),
                    "Use Android screen lock after hiding or leaving R34V.",
                ) { on ->
                    if (on && !lock.isDeviceSecure)
                        db.app.note("Set up a screen lock in Android first.")
                    else v.set("Require unlock", on)
                }
                Preference("Hide on background", "Stop playback and cover the screen when leaving")
                if (v.ids("Read following").isNotEmpty())
                    Entry("Reset Following read marks", icons.Refresh) {
                        v.save("Read following", emptyList())
                    }
                Entry("Clear history", icons.DeleteSweep) { v.dialog = Page("Clear history") }
                Primary("Quick hide") { v.hide() }
                if (v.ids("Hidden comments").isNotEmpty())
                    Entry("Restore hidden comments", icons.Visibility) {
                        v.save("Hidden comments", emptyList())
                    }
                if (v.ids("Hidden videos").isNotEmpty())
                    Entry(
                        "Restore hidden videos",
                        icons.Visibility,
                        "Unhide all · " + v.ids("Hidden videos").size,
                    ) {
                        v.save("Hidden videos", emptyList())
                    }
                Section("Muted topics")
                v.topics("Blocked").forEach { t ->
                    Entry(t.name, icons.Visibility, t.kind.label + " · Tap to unmute") {
                        v.switchTopic(t, "Blocked")
                    }
                }
                if (v.ids("Muted").isEmpty() && v.topics("Blocked").isEmpty())
                    Label("No muted topics", 14, Muted)
                v.ids("Muted").forEach { word ->
                    Entry(word, icons.Visibility, "Tap to unmute") { v.toggle("Muted", word) }
                }
            }
        "Storage & network" ->
            item {
                val reserved = LocalTransfers.current.values.sumOf { maxOf(it.size, it.done) }
                val ctx = LocalContext.current
                Section("Offline storage")
                Label(
                    bytes(reserved) +
                        " reserved · " +
                        bytes(ctx.filesDir.usableSpace) +
                        " free on device",
                    15,
                    Muted,
                )
                Section("Storage limit")
                Strip {
                    listOf(10, 25, 50, 0).forEach { q ->
                        Pill(if (q == 0) "No Limit" else "$q GB", q == v.quota) {
                            if (reserved > quotaBytes(q))
                                ctx.note("Remove transfers before reducing the limit")
                            else {
                                v.quota = q
                                v.storePreferences()
                            }
                        }
                    }
                }
                DownloadFolder()
                Section("Preferred quality")
                Strip {
                    listOf(1080, 720, 480, 360).forEach { q ->
                        Pill("${q}p", q == v.quality) {
                            v.quality = q
                            v.storePreferences()
                        }
                    }
                }
                Label(
                    "Rule34Video uses this quality when available. Direct links keep their source quality.",
                    14,
                    Muted,
                )
                Preference("Wi-Fi only", "Applies to network downloads")
                Preference("Pause on low battery", "Applies to newly scheduled transfers")
                Entry("Manage downloads", icons.Download) { v.go("Downloads") }
            }
        "Downloads" -> item { DownloadList(db) }
        else -> {
            val list = if (screen == "Playlist") key else screen
            val entries =
                if (screen == "Website links") v.catalog.filter { it.site } else v.clips(list)
            val historyPaused =
                screen == "History" && (v.privateSession || !v.enabled("Watch history"))
            item {
                if (screen == "Playlist")
                    Section(key.substringAfter(':'), "Delete") {
                        v.dialog = Page("Delete playlist", key)
                    }
                if (screen == "Playlist") DeviceListOptions(key, entries)
                if (screen == "History" && !historyPaused)
                    Section("Watch history", "Clear") { v.dialog = Page("Clear history") }
                if (
                    !historyPaused &&
                        entries.isNotEmpty() &&
                        screen in listOf("Queue", "Playlist", "Watch later")
                ) {
                    Strip {
                        Pill("Play all", true, icons.PlayArrow) {
                            val playable = entries.filter { !it.site || watchPage(it.uri) }
                            if (playable.isNotEmpty()) {
                                v.enqueueVideos(playable, true)
                            }
                        }
                        Pill("Shuffle", image = icons.Shuffle) {
                            v.enqueueVideos(
                                entries.filter { !it.site || watchPage(it.uri) },
                                true,
                                true,
                            )
                        }
                        if (screen == "Queue") Pill("Clear queue") { v.save("Queue", emptyList()) }
                    }
                }
                if (!historyPaused) BatchEntry(entries)
                if (historyPaused)
                    NoItems("History is paused.", "Privacy settings") { v.go("Privacy & safety") }
                else if (entries.isEmpty())
                    NoItems("Nothing here yet.", "Browse videos") { v.tab("Home") }
            }
            if (!historyPaused)
                itemsIndexed(entries, key = { _, c -> c.id }) { i, c ->
                    CardVideo(c, true)
                    if (
                        v.signedIn &&
                            !v.privateSession &&
                            watchPage(c.uri) &&
                            screen in
                                setOf("Playlist", "Favourites", "Watch later", "Website links")
                    ) {
                        TextButton(onClick = { v.go("Account saves", c.uri) }) {
                            Text("Copy to account…")
                        }
                    }
                    if (screen == "Bookmarks")
                        Pill("Jump to " + clock(v.marks[c.id] ?: 0), true) {
                            v.play(c, v.marks[c.id])
                        }
                    if (screen in listOf("Queue", "Playlist", "Bookmarks", "History"))
                        Strip {
                            if (i > 0 && screen in listOf("Queue", "Playlist"))
                                Pill("Move up", image = icons.KeyboardArrowUp) {
                                    val ids = v.ids(list).toMutableList()
                                    java.util.Collections.swap(
                                        ids,
                                        ids.indexOf(c.id),
                                        ids.indexOf(entries[i - 1].id),
                                    )
                                    v.save(list, ids)
                                }
                            Pill("Remove") {
                                v.toggle(list, c.id)
                                if (screen == "History") {
                                    v.positions.remove(c.id)
                                    db.app.prefs().edit().remove("pos:" + c.id).apply()
                                }
                                if (screen == "Bookmarks") {
                                    v.marks.remove(c.id)
                                    db.app.prefs().edit().remove("mark:" + c.id).apply()
                                }
                            }
                        }
                }
        }
    }
}

@Composable
fun DownloadList(db: Downloads) {
    val files = LocalTransfers.current.values.toList()
    val v = LocalLibrary.current
    val used = files.sumOf { it.done }
    BatchEntry(v.clips("Queue") + v.clips("Watch later") + v.clips("Favourites"))
    Section("Device storage", "Manage") { v.go("Storage & network") }
    if (v.quota != 0)
        LinearProgressIndicator(
            { (used.toFloat() / quotaBytes(v.quota)).coerceIn(0f, 1f) },
            Modifier.fillMaxWidth(),
            color = Red,
            trackColor = Panel,
        )
    Label(
        bytes(used) + if (v.quota == 0) " used · No Limit" else " used of " + v.quota + " GB",
        14,
        Muted,
        mod = Modifier.padding(vertical = 10.dp),
    )
    if (files.isEmpty())
        NoItems("Open a video and choose Download to save it here.", "Browse videos") {
            v.tab("Home")
        }
    for (ready in listOf(false, true)) {
        val group = files.filter { (it.phase == Phase.Ready) == ready }
        if (group.isEmpty()) continue
        Section(if (ready) "Available offline" else "Transfers")
        group.forEach { x ->
            val c = (v.userClips + samples).firstOrNull { it.id == x.key } ?: return@forEach
            val active = x.phase in listOf(Phase.Queued, Phase.Running)
            val quality = if (x.quality == 0) "Original" else "${x.quality}p"
            val progress = if (x.size <= 0) 0f else (x.done.toFloat() / x.size).coerceIn(0f, 1f)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(c, Modifier.fillMaxWidth(.25f).aspectRatio(16 / 9f))
                Column(Modifier.weight(1f).padding(start = 9.dp)) {
                    Label(c.title, 15, bold = true, lines = 2)
                    Label(
                        if (ready) "$quality · " + bytes(x.size)
                        else x.message.ifEmpty { x.phase.name + " · " + bytes(x.done) },
                        13,
                        Muted,
                    )
                }
                when {
                    ready -> Tool(icons.PlayArrow, "Play offline", Tint) { v.play(c) }
                    active -> Tool(icons.Pause, "Pause download", Tint) { db.pause(x.key) }
                    x.memberOnly && !v.signedIn ->
                        Tool(icons.Person, "Sign in to resume", Tint) { v.go("Sign in") }
                    else -> Tool(icons.Refresh, "Resume or retry", Tint) { db.start(c, x.quality) }
                }
                Tool(if (ready) icons.DeleteOutline else icons.Close, "Remove download", Muted) {
                    v.dialog = Page("Remove download", x.key)
                }
            }
            if (!ready)
                LinearProgressIndicator(
                    { progress },
                    Modifier.fillMaxWidth(),
                    color = Red,
                    trackColor = Panel,
                )
        }
    }
}
