package dev.r34v.app

import android.view.ViewGroup
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun rememberPlayer(): ExoPlayer {
    val ctx = LocalContext.current
    val v = LocalLibrary.current
    // A direct stream and a local file have different data sources and decoder lifetimes.
    val player =
        remember(v.stream != null) {
            ExoPlayer.Builder(
                    ctx,
                    androidx.media3.exoplayer
                        .DefaultRenderersFactory(ctx)
                        .setEnableDecoderFallback(true)
                        .apply {
                            if (android.os.Build.VERSION.SDK_INT == 30)
                                forceDisableMediaCodecAsynchronousQueueing()
                        },
                )
                .build()
                .apply {
                    setAudioAttributes(AudioAttributes.DEFAULT, true)
                    setHandleAudioBecomingNoisy(true)
                }
        }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(player, owner) {
        val listener = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        owner.lifecycle.addObserver(listener)
        onDispose {
            owner.lifecycle.removeObserver(listener)
            player.release()
        }
    }
    val clip = v.current
    DisposableEffect(player, clip, v.playbackRequest) {
        // Stop the old decoder before swapping a stream for its local copy.
        player.stop()
        player.clearMediaItems()
        if (clip != null) {
            val db = Downloads.get(ctx)
            val local = db.local(clip.id)
            if (db.transfers.value[clip.id]?.phase == Phase.Ready && local != null) {
                player.setMediaItem(MediaItem.fromUri(local), v.seekTo)
            } else if (clip.site) {
                val stream = v.stream
                if (stream != null && siteMedia(stream.url)) {
                    val factory = DefaultMediaSourceFactory(OkHttpDataSource.Factory(streamClient))
                    player.setMediaSource(
                        factory.createMediaSource(MediaItem.fromUri(stream.url)),
                        v.seekTo,
                    )
                } else player.clearMediaItems()
            } else player.setMediaItem(MediaItem.fromUri(clip.source(v.quality)), v.seekTo)
            player.prepare()
            player.play()
        }
        val listener =
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && clip != null) {
                        v.record(clip, player.duration, player.duration)
                        if (v.queueRun || v.enabled("Autoplay queue")) {
                            val queue = v.clips("Queue")
                            val index = queue.indexOfFirst { it.id == clip.id }
                            if (index >= 0) queue.getOrNull(index + 1)?.let { v.play(it) }
                        }
                    }
                }
            }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            if (
                clip != null &&
                    player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM) &&
                    (clip.sample || v.userClips.any { it.id == clip.id })
            )
                v.record(clip, player.currentPosition, player.duration)
        }
    }
    LaunchedEffect(player, clip, v.speed, v.enabled("Loop video")) {
        player.setPlaybackSpeed(v.speed)
        player.repeatMode =
            if (v.enabled("Loop video") || v.shortPlayback) Player.REPEAT_MODE_ONE
            else Player.REPEAT_MODE_OFF
    }
    LaunchedEffect(player, clip) {
        if (clip != null)
            while (true) {
                delay(1500)
                if (player.isPlaying) v.record(clip, player.currentPosition, player.duration)
            }
    }
    return player
}

@Composable
fun Mini(c: Clip, player: ExoPlayer) {
    val v = LocalLibrary.current
    var playing by remember { mutableStateOf(player.isPlaying) }
    LaunchedEffect(player) {
        while (true) {
            playing = player.isPlaying
            delay(300)
        }
    }
    Row(
        Modifier.fillMaxWidth().background(Panel).clickable { v.showPlayer = true }.padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(c, Modifier.width(78.dp).aspectRatio(16 / 9f))
        Label(c.title, 14, bold = true, mod = Modifier.weight(1f).padding(start = 8.dp), lines = 2)
        Tool(if (playing) icons.Pause else icons.PlayArrow, "Toggle playback") {
            if (player.isPlaying) player.pause()
            else {
                if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                player.play()
            }
        }
        Tool(icons.Close, "Close player") { v.stopPlayback() }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun Watch(c: Clip, player: ExoPlayer) {
    val v = LocalLibrary.current
    var section by remember(c) { mutableStateOf("Related") }
    var error by remember(c, v.playbackRequest) { mutableStateOf(false) }
    val follow = c.author in v.ids("Following")
    val saved =
        c.id in v.ids("Favourites") ||
            c.id in v.ids("Watch later") ||
            v.lists.any { (k, ids) -> k.startsWith("playlist:") && c.id in ids }
    var retryRenderer by remember(c, player, v.playbackRequest) { mutableStateOf(false) }
    LaunchedEffect(retryRenderer, player, c, v.playbackRequest) {
        if (retryRenderer) {
            // Wait for the codec to finish shutting down before asking Media3 to prepare again.
            delay(500)
            if (player.playerError != null && player.playbackState == Player.STATE_IDLE) {
                player.prepare()
            }
        }
    }
    DisposableEffect(c, player, v.playbackRequest) {
        val listener =
            object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    Diagnostics.record(Event.PLAYER, e)
                    val rendererFailed =
                        (e as? androidx.media3.exoplayer.ExoPlaybackException)?.type ==
                            androidx.media3.exoplayer.ExoPlaybackException.TYPE_RENDERER
                    if (rendererFailed && !retryRenderer) retryRenderer = true else error = true
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) {
                        error = false
                        retryRenderer = false
                    }
                }
            }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth()
                .background(Color.Black)
                .then(
                    if (v.fullscreen) Modifier.fillMaxHeight() else Modifier.aspectRatio(16f / 9f)
                )
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        layoutParams = ViewGroup.LayoutParams(-1, -1)
                    }
                },
                update = { it.player = player },
                modifier = Modifier.matchParentSize(),
                onRelease = { it.player = null },
            )
            if (!error) key(c.id, v.playbackRequest) { VideoControls(player) }
            if (error)
                Column(
                    Modifier.background(Ink).fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Label("Video unavailable. Check the connection or file access.", 15)
                    Pill("Retry", true) {
                        error = false
                        if (c.site) v.play(c, player.currentPosition)
                        else {
                            player.prepare()
                            player.play()
                        }
                    }
                }
            if (error)
                Tool(icons.KeyboardArrowDown, "Close video") {
                    v.fullscreen = false
                    v.showPlayer = false
                }
        }
        if (!v.fullscreen)
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                item {
                    Label(c.title, 22, bold = true, mod = Modifier.padding(top = 16.dp))
                    val playing = v.stream
                    val options = v.playingInfo?.streams.orEmpty()
                    if (playing != null && options.size > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Choice(playing.label, playing, options.associateWith { it.label }) {
                                option ->
                                v.begin(c, player.currentPosition, v.playingInfo, option)
                            }
                            val stats =
                                v.playingInfo
                                    ?.details
                                    ?.facts
                                    .orEmpty()
                                    .joinToString(" · ")
                                    .ifEmpty { c.metadata }
                            Label(
                                stats,
                                14,
                                Muted,
                                mod = Modifier.padding(start = 12.dp),
                                lines = 2,
                            )
                        }
                    } else
                        Label(
                            when {
                                LocalTransfers.current[c.id]?.phase == Phase.Ready ->
                                    "Offline copy available"
                                c.site -> v.stream?.label.orEmpty()
                                c.sample -> "Illustrated sample reel · 16 seconds"
                                c.remote -> "Direct link · Original quality"
                                else -> "On this device"
                            },
                            14,
                            Muted,
                        )
                    if (watchPage(c.uri)) {
                        val facts =
                            v.playingInfo?.details?.facts.orEmpty().joinToString(" · ").ifEmpty {
                                c.metadata
                            }
                        if ((playing == null || options.size <= 1) && facts.isNotBlank())
                            Label(facts, 14, Muted, lines = 2)
                        WatchActions(c, { player.currentPosition }, saved)
                        CreditRows(c)
                    } else
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Cover(c, Modifier.size(40.dp), true)
                            Label(
                                c.author,
                                16,
                                bold = true,
                                mod =
                                    Modifier.weight(1f)
                                        .clickable {
                                            v.showPlayer = false
                                            v.go("Creator", c.author)
                                        }
                                        .padding(10.dp),
                                lines = 2,
                            )
                            Pill(if (follow) "Following" else "Follow", !follow) {
                                v.toggle("Following", c.author)
                            }
                        }
                    if (!watchPage(c.uri))
                        Strip {
                            Pill(
                                if (saved) "Saved on device" else "Save on device",
                                saved,
                                icons.BookmarkBorder,
                            ) {
                                v.dialog = Page("Save", c.id)
                            }
                            Pill("Download", image = icons.Download) {
                                v.dialog = Page("Download", c.id)
                            }
                            Pill(
                                if (c.id in v.ids("Bookmarks")) "Marked" else "Mark",
                                image = icons.Flag,
                            ) {
                                v.mark(c, player.currentPosition)
                            }
                            Tool(icons.MoreHoriz, "More actions") {
                                v.dialog = Page("Actions", c.id)
                            }
                        }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf("Related", "Queue", "Details").forEach { s ->
                            TextButton(onClick = { section = s }) {
                                Label(s, 15, if (section == s) Tint else Muted, true)
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(bottom = 14.dp), color = Panel)
                }
                if (section == "Details")
                    item {
                        v.playingInfo?.details?.let { DetailText(it) }
                        if (c.tags.isNotEmpty() || c.credits?.tags?.isNotEmpty() == true)
                            Label("Tags", 18, bold = true)
                        Strip {
                            (c.credits?.tags.orEmpty().map { it.name } + c.tags)
                                .distinct()
                                .forEach { t ->
                                    Pill(t) {
                                        v.showPlayer = false
                                        if (watchPage(c.uri)) {
                                            val url =
                                                c.credits?.tags?.firstOrNull { it.name == t }?.url
                                            if (url != null) v.go("Tag details", url)
                                            else {
                                                v.chooseSource(true)
                                                v.entity = ""
                                                v.onlineQuery = t
                                                v.onlineFilter = SearchFilters()
                                                v.searchFeed.reset(liveSearch(t))
                                                v.go("Search")
                                            }
                                        } else v.go("Tag", t)
                                    }
                                }
                        }
                        Entry(
                            "Add to queue",
                            androidx.compose.material.icons.Icons.AutoMirrored.Rounded.PlaylistAdd,
                        ) {
                            v.save("Queue", v.ids("Queue") + c.id)
                            section = "Queue"
                        }
                        Entry("More actions", icons.MoreHoriz) { v.dialog = Page("Actions", c.id) }
                    }
                else {
                    val items =
                        if (section == "Queue") v.clips("Queue")
                        else if (c.site)
                            v.playingInfo?.related.orEmpty().map(v::card).filterNot(v::muted)
                        else
                            v.catalog
                                .filter { it != c && !it.site }
                                .sortedByDescending { other -> other.terms.count { it in c.terms } }
                    if (section == "Queue")
                        item {
                            Entry(
                                "Manage queue",
                                androidx.compose.material.icons.Icons.AutoMirrored.Rounded
                                    .PlaylistPlay,
                            ) {
                                v.showPlayer = false
                                v.go("Queue")
                            }
                        }
                    if (items.isEmpty())
                        item {
                            if (c.site && section != "Queue")
                                Entry(
                                    "Load related videos",
                                    icons.Refresh,
                                    "From this video’s page",
                                ) {
                                    v.showPlayer = false
                                    v.go("Related videos", c.uri)
                                }
                            else Label("No videos here yet.", 15, Muted)
                        }
                    items(items, key = { it.id }) {
                        if (section != "Queue" && c.site) LiveCard(it, true)
                        else CardVideo(it, true)
                    }
                    if (
                        section == "Related" &&
                            v.playingInfo?.details?.moreRelated == true &&
                            items.isNotEmpty()
                    )
                        item {
                            Entry("More related videos", icons.PlayArrow) {
                                v.showPlayer = false
                                v.go("Related videos", c.uri)
                            }
                        }
                }
            }
    }
}
