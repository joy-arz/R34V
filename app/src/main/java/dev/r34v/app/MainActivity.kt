package dev.r34v.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val Red = Color(0xFFDB434E)
val Tint = Color(0xFFFF8089)
val Ink = Color(0xFF101214)
val Panel = Color(0xFF1D2124)
val Paper = Color(0xFFF5F7F8)
val Muted = Color(0xFFADB5BC)
val Shape12 = RoundedCornerShape(12.dp)
val LocalLibrary = staticCompositionLocalOf<Library> { error("Library missing") }
val LocalTransfers = compositionLocalOf<Map<String, Transfer>> { emptyMap() }
val icons = Icons.Rounded
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
val face =
    FontFamily(
        Font(
            R.font.figtree,
            weight = FontWeight.Medium,
            variationSettings = FontVariation.Settings(FontVariation.weight(500)),
        ),
        Font(
            R.font.figtree,
            weight = FontWeight.Bold,
            variationSettings = FontVariation.Settings(FontVariation.weight(700)),
        ),
    )

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "${s/60}:" + (s % 60).toString().padStart(2, '0')
}

fun bytes(n: Long): String =
    when {
        n < 1024 -> "$n B"
        n < MiB -> "${n/1024} KB"
        n < 1024 * MiB -> "%.1f MB".format(n.toDouble() / MiB)
        else -> "%.2f GB".format(n.toDouble() / MiB / 1024)
    }

fun android.content.Context.note(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

class MainActivity : ComponentActivity() {
    private val lib by viewModels<Library>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && intent.action == Intent.ACTION_SEND) {
            lib.shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.take(4000).orEmpty()
            if (lib.shared.isNotEmpty()) lib.dialog = Page("Add link")
        }
        setContent {
            val v = lib
            val bg = if (v.enabled("OLED black")) Color.Black else Ink
            val files by Downloads.get(this).transfers.collectAsStateWithLifecycle()
            val secure =
                v.enabled("Secure screen") ||
                    v.enabled("Require unlock") ||
                    v.privateSession ||
                    v.page.screen in accessForms ||
                    v.page.screen in privateRoutes ||
                    v.page.screen == "Diagnostics"
            val full = v.fullscreen
            LaunchedEffect(secure, full) {
                if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                if (full) controller.hide(WindowInsetsCompat.Type.systemBars())
                else controller.show(WindowInsetsCompat.Type.systemBars())
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
            CompositionLocalProvider(LocalLibrary provides v, LocalTransfers provides files) {
                MaterialTheme(
                    colorScheme =
                        darkColorScheme(
                            background = bg,
                            surface = bg,
                            surfaceContainerHigh = Panel,
                            primary = Tint,
                            onPrimary = Color.Black,
                            onSurface = Paper,
                            onBackground = Paper,
                            outline = Muted,
                        )
                ) {
                    Box(
                        Modifier.fillMaxSize()
                            .background(bg)
                            .then(if (full) Modifier else Modifier.safeDrawingPadding())
                            .imePadding()
                    ) {
                        when {
                            !v.accepted -> Welcome { finishAndRemoveTask() }
                            v.hidden -> Hidden()
                            else -> Root()
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (
            !isChangingConfigurations &&
                lib.accepted &&
                (lib.enabled("Hide on background") ||
                    lib.enabled("Require unlock") ||
                    lib.privateSession) &&
                !picking
        )
            lib.hide()
    }

    var picking = false
}

@Composable
fun Label(
    s: String,
    size: Int = 16,
    color: Color = Paper,
    bold: Boolean = false,
    mod: Modifier = Modifier,
    lines: Int = Int.MAX_VALUE,
) {
    Text(
        s,
        mod,
        color,
        fontSize = size.sp,
        fontFamily = face,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
        lineHeight = (size * 1.28).sp,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Tool(image: ImageVector, label: String, color: Color = Paper, action: () -> Unit) {
    IconButton(onClick = action) {
        Icon(image, label, tint = color, modifier = Modifier.size(23.dp))
    }
}

@Composable
fun Pill(text: String, active: Boolean = false, image: ImageVector? = null, action: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clickable(onClick = action),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.clip(Shape12)
                .background(if (active) Red else Panel)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (image != null)
                Icon(image, null, Modifier.size(18.dp), tint = if (active) Color.Black else Paper)
            Label(text, 14, if (active) Color.Black else Paper, true)
        }
    }
}

@Composable
fun Primary(text: String, active: Boolean = true, action: () -> Unit) {
    Button(
        action,
        Modifier.fillMaxWidth().heightIn(min = 50.dp),
        shape = Shape12,
        colors = ButtonDefaults.buttonColors(containerColor = if (active) Red else Panel),
    ) {
        Label(text, 16, if (active) Color.Black else Paper, true)
    }
}

@Composable
fun Section(title: String, link: String = "", onClick: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(title, 20, bold = true, mod = Modifier.weight(1f))
        if (link.isNotEmpty()) TextButton(onClick = onClick) { Label(link, 14, Tint, true) }
    }
}

@Composable
fun Entry(
    title: String,
    icon: ImageVector,
    detail: String = "",
    value: String = "",
    action: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = action)
            .padding(vertical = 9.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(38.dp).background(Panel, Shape12), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(21.dp), tint = Paper)
        }
        Column(Modifier.weight(1f)) {
            Label(title, 16, bold = true)
            if (detail.isNotBlank()) Label(detail, 14, Muted)
        }
        if (value.isNotBlank()) Label(value, 14, Muted)
        Icon(icons.ChevronRight, null, Modifier.size(19.dp), tint = Muted)
    }
}

@Composable
fun SwitchRow(title: String, checked: Boolean, detail: String = "", toggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { toggle(!checked) }.padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Label(title, 16, bold = true)
            if (detail.isNotEmpty()) Label(detail, 14, Muted)
        }
        Switch(
            checked,
            toggle,
            colors = SwitchDefaults.colors(checkedTrackColor = Red, checkedThumbColor = Color.Black),
        )
    }
}

@Composable
fun Preference(key: String, detail: String = "") {
    val v = LocalLibrary.current
    SwitchRow(key, v.enabled(key), detail) { v.set(key, it) }
}

@Composable
fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.mark), null, Modifier.size(39.dp))
        Label("R34", 26, bold = true)
        Label("V", 26, Red, true)
    }
}

@Composable
fun Cover(c: Clip, mod: Modifier = Modifier, avatar: Boolean = false, progress: Float = 0f) {
    val v = LocalLibrary.current
    val hide = v.enabled("Blur artwork")
    val ctx = LocalContext.current
    val ready = LocalTransfers.current[c.id]?.phase == Phase.Ready
    val remoteCover = c.thumbnail.takeIf { c.site && trustedPoster(it) }
    val offlineCover =
        remember(c.id, ready, hide, avatar) {
            if (c.site && ready && !hide && !avatar)
                Downloads.get(ctx).cover(c.id).takeIf { it.isFile }
            else null
        }
    val poster = offlineCover ?: remoteCover
    var posterError by remember(c.id, poster) { mutableStateOf(false) }
    val usePoster = !hide && !avatar && poster != null && !posterError
    val frame by
        produceState<ImageBitmap?>(null, c.id, hide, ready, usePoster) {
            value = null
            if (
                !hide &&
                    !usePoster &&
                    (c.sample || (!c.site || ready) && !avatar && (ready || !c.remote))
            ) {
                value =
                    withContext(Dispatchers.IO) {
                        val retriever = android.media.MediaMetadataRetriever()
                        try {
                            if (c.sample) {
                                ctx.assets.openFd(c.source(360).removePrefix("asset:///")).use {
                                    file ->
                                    retriever.setDataSource(
                                        file.fileDescriptor,
                                        file.startOffset,
                                        file.length,
                                    )
                                }
                            } else if (ready)
                                retriever.setDataSource(ctx, Downloads.get(ctx).local(c.id)!!)
                            else retriever.setDataSource(ctx, Uri.parse(c.uri))
                            if (android.os.Build.VERSION.SDK_INT >= 27)
                                retriever
                                    .getScaledFrameAtTime(
                                        0,
                                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                        640,
                                        360,
                                    )
                                    ?.asImageBitmap()
                            else retriever.frameAtTime?.asImageBitmap()
                        } catch (_: Exception) {
                            null
                        } finally {
                            retriever.release()
                        }
                    }
            }
        }
    Box(
        mod.clip(if (avatar) CircleShape else Shape12).background(Panel),
        contentAlignment = Alignment.Center,
    ) {
        if (usePoster) {
            coil.compose.AsyncImage(
                model = poster,
                onError = { posterError = true },
                imageLoader = v.images,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else if (frame != null && !hide)
            Image(frame!!, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        else
            Icon(
                if (hide) icons.VisibilityOff else if (c.site) icons.Language else icons.Movie,
                null,
                tint = Muted,
            )
        if (!avatar && c.seconds > 0)
            Label(
                clock(1000L * c.seconds),
                12,
                Color.White,
                true,
                Modifier.align(Alignment.BottomEnd)
                    .padding(7.dp)
                    .background(Color.Black.copy(.82f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        if (progress > 0f && !avatar)
            LinearProgressIndicator(
                { progress },
                Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                color = Red,
                trackColor = Color.Gray,
            )
    }
}

@Composable
fun CardVideo(c: Clip, compact: Boolean = false, live: Boolean = false) {
    if (live) LoadCredits(c)
    val v = LocalLibrary.current
    val progress =
        if (v.privateSession || !v.enabled("Watch history") || c.seconds == 0) 0f
        else (v.positions[c.id] ?: 0L) / (1000f * c.seconds)
    val detail =
        when {
            LocalTransfers.current[c.id]?.phase == Phase.Ready -> "Available offline"
            watchPage(c.uri) -> c.metadata
            c.site -> "Website bookmark"
            c.sample -> "Sample reel"
            c.remote -> "Direct video"
            else -> "Local video"
        }
    Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 12.dp else 18.dp)) {
        if (!compact)
            Cover(
                c,
                Modifier.fillMaxWidth().aspectRatio(16 / 9f).clickable { v.play(c) },
                progress = progress,
            )
        Row(
            Modifier.fillMaxWidth().padding(top = if (compact) 0.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (compact)
                Cover(
                    c,
                    Modifier.fillMaxWidth(.34f).aspectRatio(16 / 9f).clickable { v.play(c) },
                    progress = progress,
                )
            else if (!watchPage(c.uri))
                Cover(c, Modifier.size(38.dp).clickable { v.go("Creator", c.author) }, true)
            Column(
                Modifier.weight(1f).clickable { v.play(c) }.heightIn(min = 48.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Label(c.title, if (compact) 15 else 17, bold = true, lines = 2)
                if (watchPage(c.uri)) {
                    c.credits?.let { info ->
                        Label(
                            if (info.artists.isEmpty()) "Artist not listed"
                            else info.artistLabel + " · " + info.artistNames,
                            14,
                            if (info.artists.size == 1) Tint else Paper,
                            mod =
                                Modifier.clickable(enabled = info.artists.isNotEmpty()) {
                                        if (info.artists.size == 1)
                                            v.go("Artist", info.artists.first().url)
                                        else {
                                            v.selected = c
                                            v.dialog = Page("Actions", c.id)
                                        }
                                    }
                                    .padding(vertical = 5.dp),
                            lines = 2,
                        )
                        Label(
                            info.uploader?.let { "Uploaded by " + it.name }
                                ?: "Uploader not listed",
                            13,
                            Muted,
                            mod =
                                Modifier.clickable(enabled = info.uploader != null) {
                                        info.uploader?.let { v.go("Member", it.url) }
                                    }
                                    .padding(vertical = 5.dp),
                            lines = 1,
                        )
                    }
                    if (detail.isNotBlank()) Label(detail, 13, Muted, lines = 1)
                } else
                    Label(
                        if (compact || detail.isBlank()) c.author else c.author + " · " + detail,
                        13,
                        Muted,
                        lines = 2,
                    )
            }
            Tool(icons.MoreVert, "Actions for " + c.title) {
                v.selected = c
                v.dialog = Page("Actions", c.id)
            }
        }
    }
}

@Composable
fun Welcome(exit: () -> Unit) {
    val v = LocalLibrary.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
    ) {
        Brand()
        Label("Your private library", 30, bold = true)
        Label(
            "For adults only. Continue only if you’re at least 18 and meet the age requirement where you live.",
            17,
        )
        Label(
            "Open your videos, keep private lists and save authorised media offline. Explore loads public videos, covers and credits from Rule34Video. Choose My videos to browse your own library.",
            16,
            Muted,
        )
        Label("Watch history starts off. Artwork is hidden until you turn it on.", 15, Muted)
        Primary("I’m eligible · Browse Rule34Video") { v.accept(false, true) }
        if (BuildConfig.DEBUG) Primary("I’m eligible · Try sample reels", false) { v.accept(true) }
        Primary("I’m eligible · Start empty", false) { v.accept(false) }
        TextButton(onClick = exit) { Label("Exit", 16, Tint, true) }
    }
}

@Composable
fun Hidden() {
    val v = LocalLibrary.current
    Column(
        Modifier.fillMaxSize().padding(36.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icons.VisibilityOff, null, Modifier.size(44.dp), tint = Muted)
        Spacer(Modifier.height(22.dp))
        val context = LocalContext.current
        val unlock =
            androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (result.resultCode == android.app.Activity.RESULT_OK) v.hidden = false
            }
        val locked = v.enabled("Require unlock")
        Primary(if (locked) "Unlock R34V" else "Show library") {
            if (!locked) v.hidden = false
            else {
                val manager = context.getSystemService(android.app.KeyguardManager::class.java)
                @Suppress("DEPRECATION")
                val intent = manager.createConfirmDeviceCredentialIntent("Unlock R34V", null)
                if (intent == null) context.note("Set up Android screen lock to unlock R34V.")
                else unlock.launch(intent)
            }
        }
    }
}

val tabs =
    listOf(
        "Home" to icons.Home,
        "Explore" to icons.Explore,
        "Following" to icons.Subscriptions,
        "Library" to icons.VideoLibrary,
    )

@Composable
fun TopBar() {
    val v = LocalLibrary.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 62.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (v.stack.size > 1)
            Tool(androidx.compose.material.icons.Icons.AutoMirrored.Rounded.ArrowBack, "Back") {
                v.stack.removeAt(v.stack.lastIndex)
            }
        if (v.page.screen == "Home") Brand()
        else
            Label(
                v.page.screen,
                if (v.stack.size > 1) 21 else 26,
                bold = true,
                mod = Modifier.padding(start = 8.dp).weight(1f),
                lines = 1,
            )
        if (v.page.screen == "Home") Spacer(Modifier.weight(1f))
        if (v.stack.size == 1) {
            Tool(
                if (v.enabled("Blur artwork")) icons.VisibilityOff else icons.Visibility,
                "Toggle artwork",
            ) {
                v.set("Blur artwork", !v.enabled("Blur artwork"))
            }
            if (v.page.screen != "Library")
                Tool(icons.Search, "Search") {
                    if (v.page.screen == "Following") v.chooseSource(true)
                    if (v.page.screen == "Explore") v.chooseSource(v.exploreOnline)
                    v.entity = ""
                    v.go("Search")
                }
            if (v.page.screen == "Library")
                Tool(icons.AddCircleOutline, "Add video") { v.dialog = Page("Add") }
            else Tool(icons.Download, "Downloads") { v.go("Downloads") }
        }
        if (v.page.screen == "Library" || v.page.screen == "Downloads")
            Tool(icons.Settings, "Settings") {
                v.go(if (v.page.screen == "Downloads") "Storage & network" else "Settings")
            }
        else if (v.page.screen == "Home")
            Tool(icons.AccountCircle, "Account", Tint) { v.go("Account") }
    }
}

@Composable
fun Root() {
    val v = LocalLibrary.current
    val ctx = LocalContext.current
    val player = rememberPlayer()
    BackHandler(v.showPlayer || v.stack.size > 1 || v.page.screen != "Home") {
        when {
            v.fullscreen -> v.fullscreen = false
            v.showPlayer -> v.showPlayer = false
            v.stack.size > 1 -> v.stack.removeAt(v.stack.lastIndex)
            else -> v.tab("Home")
        }
    }
    val states = remember { mutableMapOf<Page, LazyListState>() }
    val limits = remember { mutableStateMapOf<Page, Int>() }
    val scopes = remember { mutableMapOf<Page, Any>() }
    if (v.showPlayer && v.current != null) Watch(v.current!!, player)
    else
        Column(Modifier.fillMaxSize()) {
            TopBar()
            val page = v.page
            val explore = page.screen == "Explore"
            val canBrowse = explore || page.screen in listOf("Home", "Search")
            if (canBrowse) SourceBar(v)
            if (page.screen == "Following" || page.screen == "Manage follows") {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    if (page.screen == "Following") FollowingScreen(v) else ManageFollows(v)
                }
            } else if (page.screen == "Diagnostics") {
                Box(Modifier.weight(1f)) { DiagnosticPanel() }
            } else if (page.screen == "Batch download") {
                Box(Modifier.weight(1f)) { BatchScreen(v) }
            } else if (page.screen == "Connection" || page.screen == "Updates") {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    if (page.screen == "Connection") Connections() else Updates()
                }
            } else if (page.screen in memberRoutes) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    key(page, v.member, v.signedIn, v.privateSession) { MemberScreen(page) }
                }
            } else if (canBrowse && (if (explore) v.exploreOnline else v.online)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    key(page.screen) { NativeFeed(v, page.screen == "Search", explore) }
                }
            } else {
                val scope =
                    if (page.screen in listOf("Search", "Home"))
                        listOf(v.query, v.includes, v.excludes, v.sort, v.randomOrder)
                    else page
                val state =
                    remember(page, scope) {
                        if (scopes[page] != scope) {
                            scopes[page] = scope
                            states[page] = LazyListState()
                            limits[page] = 6
                        }
                        states.getValue(page)
                    }
                val results =
                    when (page.screen) {
                        "Home",
                        "Search" -> v.results()
                        "Explore" -> v.catalog
                        "Creator",
                        "Tag" -> v.catalog.filter { page.key in it.terms }
                        else -> emptyList()
                    }
                val limit = limits[page] ?: 6
                LaunchedEffect(state, limit, results.size) {
                    if (limit < results.size)
                        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                            .collect { last ->
                                val next = growWindow(limit, last, results.size)
                                if (next > limit) limits[page] = next
                            }
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        Modifier.widthIn(max = 720.dp).fillMaxSize(),
                        state = state,
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 22.dp),
                    ) {
                        content(page, v, Downloads.get(ctx), results.take(limit), results.size)
                    }
                }
            }
            v.current?.let { Mini(it, player) }
            Row(Modifier.fillMaxWidth().background(Color(0xFF15191B)).padding(vertical = 6.dp)) {
                tabs.forEach { (title, icon) ->
                    val on =
                        if (v.page.screen in listOf("Downloads", "Storage & network"))
                            title == "Library"
                        else v.stack.first().screen == title
                    Column(
                        Modifier.weight(1f).clickable { v.tab(title) }.padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(icon, null, tint = if (on) Red else Muted)
                        Label(title, 12, if (on) Tint else Muted, on)
                    }
                }
            }
        }
    v.dialog?.let { key(it) { Dialogs(it) } }
}
