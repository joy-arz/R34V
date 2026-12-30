package dev.r34v.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import org.jsoup.nodes.Document

internal enum class Kind(val label: String, val route: String) {
    ARTIST("Artist", "Artist"),
    MEMBER("Uploader", "Member"),
    TAG("Tag", "Tag details"),
    CATEGORY("Category", "Category"),
    PLAYLIST("Playlist", "Online playlist"),
}

internal data class Topic(val kind: Kind, val name: String, val url: String) {
    val feedUrl
        get() = if (kind == Kind.MEMBER) url + "videos/" else url

    fun encode() = JSONObject().put("name", name).put("url", url).toString()

    fun open(v: Library) {
        if (kind.route.isEmpty()) v.openLive(url) else v.go(kind.route, url)
    }
}

internal fun topic(name: String, raw: String): Topic? {
    val u = raw.toHttpUrlOrNull()?.takeIf(::firstParty) ?: return null
    val path = u.encodedPath.trim('/')
    val kind =
        when {
            path.matches(Regex("members/[0-9]+(/videos)?")) -> Kind.MEMBER
            path.matches(Regex("models/[^/]+")) -> Kind.ARTIST
            path.matches(Regex("tags/[^/]+")) -> Kind.TAG
            path.matches(Regex("categories/[^/]+")) -> Kind.CATEGORY
            path.matches(Regex("playlists/[0-9]+(/[^/]+)?")) -> Kind.PLAYLIST
            else -> return null
        }
    if (name.isBlank()) return null
    return Topic(
        kind,
        name.trim().take(150),
        site((if (kind == Kind.MEMBER) path.removeSuffix("/videos") else path) + "/"),
    )
}

internal fun Library.topics(key: String = "Sources") =
    ids(key).mapNotNull {
        runCatching {
                val o = JSONObject(it)
                topic(o.getString("name"), o.getString("url"))
            }
            .getOrNull()
    }

internal fun Library.switchTopic(target: Topic, key: String = "Sources") {
    val existing = topics(key)
    val next =
        if (existing.any { it.url == target.url }) existing.filterNot { it.url == target.url }
        else listOf(target) + existing
    save(key, next.map { it.encode() })
    following.reset()
}

internal fun Clip.matchesSource(t: Topic): Boolean =
    when (t.kind) {
        Kind.ARTIST -> credits?.artists?.any { it.url == t.url } == true
        Kind.MEMBER -> credits?.uploader?.url == t.url
        Kind.TAG -> credits?.tags?.any { it.url == t.url } == true
        else -> false
    }

internal fun Library.muted(c: Clip) =
    (siteId(c.uri) in ids("Hidden videos")) ||
        c.terms.any { it in ids("Muted") } ||
        topics("Blocked").any(c::matchesSource)

internal fun Library.needsCheck(c: Clip) =
    watchPage(c.uri) &&
        (ids("Muted").isNotEmpty() || ids("Blocked").isNotEmpty()) &&
        !checkedMetadata(c)

@Composable
internal fun TopicControls(target: Topic) {
    val v = LocalLibrary.current
    val on = v.topics().any { it.url == target.url }
    val blocked = v.topics("Blocked").any { it.url == target.url }
    Strip {
        Pill(if (on) "Unfollow on device" else "Follow on device", on) { v.switchTopic(target) }
        Pill(if (blocked) "Unmute" else "Mute", blocked) { v.switchTopic(target, "Blocked") }
    }
    if (target.name in v.ids("Following") && !on)
        Pill("Link old follow to this " + target.kind.label.lowercase()) {
            v.switchTopic(target)
            v.toggle("Following", target.name)
        }
}

internal fun subscriptionTopics(doc: Document): List<Topic> {
    val items = doc.select("[data-rdp-sub-item]")
    val area =
        if (items.isNotEmpty()) items
        else
            doc.select(
                ".ma-main,.ma-content,.ma-block,.ma-card,.ma-grid,.ma-list,.ma-sub,.ma-subscriptions,.cp-cr__n,.list-subscriptions,[data-subscription-id],.subscriptions"
            )
    return area
        .select("a[href]")
        .filter { a -> !a.hasAttr("data-action") }
        .mapNotNull { a ->
            if (
                a.closest("[data-rdp-sub-item]") == null &&
                    a.closest(
                        "header,nav,aside,footer,.ma-nav,.ma-hero,.ma-ptabs,.sidebar-aside,.ma-v,article.item"
                    ) != null
            )
                return@mapNotNull null
            val label =
                a.closest("[data-rdp-sub-item]")
                    ?.attr("data-title")
                    .orEmpty()
                    .ifBlank { a.caption(".name,.ma-p__t,.ma-pl__t,.thumb_title") }
                    .ifBlank { a.text() }
                    .ifBlank { a.attr("title") }
                    .ifBlank { a.selectFirst("img")?.attr("alt").orEmpty() }
            topic(label, a.absUrl("href"))
        }
        .distinctBy { it.url }
}

internal data class FeedCursor(val url: String, val source: Topic? = null)

internal data class FeedBatch(
    val clips: List<Clip>,
    val next: String?,
    val sources: List<Topic> = emptyList(),
)

internal fun followPage(cursor: FeedCursor, doc: Document): FeedBatch {
    val src = cursor.source
    if (src == null) {
        if (doc.actionForm("login") != null) throw SignedOut()
        return FeedBatch(
            Rule34Video.parseCards(doc).values.toList(),
            doc.nextMemberPage("Subscriptions"),
            subscriptionTopics(doc),
        )
    }
    val screen =
        when (src.kind) {
            Kind.MEMBER -> "Member videos"
            Kind.PLAYLIST -> "Online playlist"
            else -> null
        }
    if (screen != null) {
        val part = parseMemberPage(doc, screen)
        return FeedBatch(part.clips, part.next)
    }
    val page = Rule34Video.parseListing(cursor.url, doc)
    return FeedBatch(page.videos, page.next)
}

internal enum class ScopeFilter(val title: String) {
    ALL("All"),
    ACCOUNT("Website subscriptions"),
    DEVICE("Device follows"),
    SAVED("Saved matches"),
}

// A foreground round fetches at most three source pages. Commit only complete
// rounds so cancelling a screen never consumes its pending cursors.
internal class FollowingFeed {
    val rows = mutableStateListOf<Clip>()
    val sources = mutableStateMapOf<String, Topic>()
    val matches = mutableStateMapOf<String, List<Topic>>()
    var only by mutableStateOf<Topic?>(null)
    val subscriptions = mutableStateMapOf<String, Topic>()
    private val cursors = ArrayDeque<FeedCursor>()
    private val seen = mutableSetOf<String>()
    private val ids = mutableSetOf<String>()
    private val failures = mutableMapOf<FeedCursor, String>()
    var unreadOnly by mutableStateOf(false)
    var filter by mutableStateOf(ScopeFilter.ALL)
    var state by mutableStateOf(LazyListState())
    var generation by mutableIntStateOf(0)
    var step by mutableIntStateOf(0)
    var started by mutableStateOf(false)
    var pending by mutableStateOf(false)
    var error by mutableStateOf("")
    var paused by mutableStateOf(false)
    private var emptyRounds = 0

    fun reset(mode: ScopeFilter = filter) {
        generation++
        if (mode == ScopeFilter.SAVED) unreadOnly = false
        filter = mode
        rows.clear()
        sources.clear()
        matches.clear()
        only = null
        subscriptions.clear()
        seen.clear()
        ids.clear()
        failures.clear()
        cursors.clear()
        state = LazyListState()
        started = false
        step = 0
        pending = false
        error = ""
        paused = false
        emptyRounds = 0
    }

    fun start(device: List<Topic>, account: Boolean) {
        if (started || filter == ScopeFilter.SAVED) return
        only?.let {
            cursors.add(FeedCursor(it.feedUrl, it))
            started = true
            pending = true
            return
        }
        if (account && filter != ScopeFilter.DEVICE)
            cursors.add(FeedCursor(site("my/subscriptions/")))
        if (filter != ScopeFilter.ACCOUNT)
            device.distinctBy { it.feedUrl }.forEach { cursors.add(FeedCursor(it.feedUrl, it)) }
        started = true
        pending = cursors.isNotEmpty()
    }

    fun resume() {
        generation++
        failures.keys.forEach { cursors.addFirst(it) }
        failures.clear()
        error = ""
        paused = false
        emptyRounds = 0
        pending = cursors.isNotEmpty()
        step++
    }

    suspend fun advance(fetch: suspend (FeedCursor) -> FeedBatch) {
        val stamp = generation
        val current = cursors.take(3)
        val results = coroutineScope {
            current
                .map { c ->
                    async {
                        try {
                            Result.success(fetch(c))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: SignedOut) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure<FeedBatch>(e)
                        }
                    }
                }
                .awaitAll()
        }
        if (generation != stamp) return
        val before = rows.size
        val pages = mutableListOf<Pair<FeedCursor, FeedBatch>>()
        for ((idx, c) in current.withIndex()) {
            cursors.removeFirst()
            val data =
                results[idx].getOrElse {
                    failures[c] = sourceMessage(it)
                    null
                } ?: continue
            seen.add(c.url)
            pages.add(c to data)
            for (t in data.sources) {
                subscriptions[t.url] = t
                if (t.feedUrl !in seen && cursors.none { it.url == t.feedUrl })
                    cursors.add(FeedCursor(t.feedUrl, t))
            }
            data.next
                ?.takeUnless { url -> url in seen || cursors.any { it.url == url } }
                ?.let { cursors.add(FeedCursor(it, c.source)) }
        }
        for (i in 0 until (pages.maxOfOrNull { it.second.clips.size } ?: 0)) {
            for ((c, page) in pages) {
                val video = page.clips.getOrNull(i) ?: continue
                c.source?.let { source ->
                    val known = matches[video.id].orEmpty()
                    if (known.none { it.url == source.url }) matches[video.id] = known + source
                    sources.putIfAbsent(video.id, source)
                }
                if (ids.add(video.id)) {
                    rows.add(video)
                    c.source?.let { sources[video.id] = it }
                }
            }
        }
        if (rows.size > before) {
            val ordered = rows.sortedByDescending { it.published }
            if (ordered != rows) {
                rows.clear()
                rows.addAll(ordered)
            }
        }
        emptyRounds = if (before == rows.size) emptyRounds + 1 else 0
        error =
            failures.entries
                .firstOrNull()
                ?.let { (it.key.source?.name ?: "Website subscriptions") + " · " + it.value }
                .orEmpty()
        pending = cursors.isNotEmpty()
        paused = pending && emptyRounds >= 3
        step++
    }
}

@Composable
internal fun FollowingScreen(v: Library) {
    val feed = v.following
    val account = v.signedIn && !v.privateSession
    val saved = feed.filter == ScopeFilter.SAVED
    val sources = v.topics()
    val blocked = v.topics("Blocked").map { it.url }
    val mode = feed.filter
    val read = if (v.privateSession) emptySet() else v.ids("Read following").toSet()
    val unread = feed.unreadOnly && !v.privateSession && !saved
    val list =
        when {
            saved ->
                v.catalog.filter { clip ->
                    (sources.any(clip::matchesSource) ||
                        clip.terms.any { it in v.ids("Following") }) && !v.muted(clip)
                }
            unread -> feed.rows.filterNot { it.id in read }
            else -> feed.rows
        }
    val nearEnd by
        remember(feed.state, list.size) {
            derivedStateOf {
                val info = feed.state.layoutInfo
                list.isEmpty() ||
                    (info.totalItemsCount >= list.size &&
                        (info.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                            info.totalItemsCount - 4)
            }
        }
    if (!v.restoring && !saved) {
        LaunchedEffect(feed.generation, account) {
            feed.start(sources.filterNot { it.url in blocked }, account)
        }
        if (nearEnd && feed.pending && !feed.paused)
            LaunchedEffect(feed.generation, feed.step) {
                val client = if (account) v.member else v.guest
                try {
                    feed.advance { cursor ->
                        withContext(Dispatchers.IO) {
                            if (cursor.source?.url in blocked) FeedBatch(emptyList(), null)
                            else followPage(cursor, client.page(cursor.url))
                        }
                    }
                } catch (e: SignedOut) {
                    if (account && v.member === client) v.clearSession()
                }
            }
    }
    LazyColumn(
        Modifier.widthIn(max = 720.dp).fillMaxSize(),
        state = feed.state,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
    ) {
        item("controls") {
            Strip {
                Tool(icons.Refresh, "Refresh following") {
                    val selected = feed.only
                    feed.reset()
                    feed.only = selected
                }
                val choices =
                    ScopeFilter.entries.associate { it.name to it.title } +
                        (sources + feed.subscriptions.values + listOfNotNull(feed.only))
                            .filterNot { it.url in blocked }
                            .associate { it.url to it.kind.label + " · " + it.name }
                val selected = feed.only?.url ?: mode.name
                Choice(choices[selected]?.take(30) ?: mode.title, selected, choices) { key ->
                    val scope = ScopeFilter.entries.find { it.name == key }
                    val source =
                        (sources + feed.subscriptions.values + listOfNotNull(feed.only)).find {
                            it.url == key
                        }
                    val known =
                        if (source != null && account) feed.subscriptions.toMap() else emptyMap()
                    feed.reset(scope ?: ScopeFilter.ALL)
                    feed.subscriptions.putAll(known)
                    feed.only = source
                }
                if (!saved && !v.privateSession)
                    Pill("Unread only", unread) {
                        feed.unreadOnly = !unread
                        feed.state = LazyListState()
                    }
            }
            Section(
                if (saved) "On this device"
                else if (unread) "Unread videos"
                else if (feed.rows.any { it.published == 0L }) "Recent videos" else "Latest videos",
                "Manage",
            ) {
                v.go("Manage follows")
            }
            if (
                !account &&
                    !v.restoring &&
                    (mode == ScopeFilter.ACCOUNT || (mode == ScopeFilter.ALL && sources.isEmpty()))
            ) {
                if (v.privateSession)
                    Label("Website subscriptions are hidden in private mode.", 14, Muted)
                else
                    Entry("Sign in", icons.Person, "Include your website subscriptions") {
                        v.go("Sign in")
                    }
            }
            if (feed.error.isNotBlank()) {
                Label(feed.error, 14, Muted)
                Pill("Retry failed sources") { feed.resume() }
            }
        }
        items(list, key = { it.id }) { raw ->
            val c = v.card(raw)
            if (!saved) LiveCard(c, source = feed.sources[raw.id], followingId = raw.id)
            else CardVideo(c)
        }
        item("status") {
            when {
                !saved && (v.restoring || !feed.started || (feed.pending && !feed.paused)) ->
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                !saved && feed.paused -> Primary("Continue loading") { feed.resume() }
                list.isEmpty() && unread -> Label("No unread videos.", 14, Muted)
                list.isEmpty() ->
                    NoItems(
                        if (saved) "No saved videos match your follows."
                        else
                            "No videos to show. Follow an artist, uploader or tag, or check your subscriptions.",
                        "Find artists",
                    ) {
                        v.go("Top artists")
                    }
                else -> Label("End of results", 14, Muted)
            }
        }
    }
}

@Composable
internal fun ManageFollows(v: Library) {
    LazyColumn(
        Modifier.widthIn(max = 720.dp).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
    ) {
        item {
            Section("Website subscriptions")
            if (v.privateSession) Label("Leave private mode to manage your account.", 14, Muted)
            else
                Entry(
                    if (v.signedIn) "Manage subscriptions" else "Sign in",
                    icons.Person,
                    "Manage subscriptions on the website",
                ) {
                    v.go(if (v.signedIn) "Subscriptions" else "Sign in")
                }
            if (!v.privateSession && v.ids("Read following").isNotEmpty())
                Pill("Clear read marks on this device") { v.save("Read following", emptyList()) }
            Section("Device follows")
            Strip {
                Pill("Artists") { v.go("Top artists") }
                Pill("Tags") { v.go("Tag dictionary") }
                Pill("Uploaders") { v.go("Community") }
            }
        }
        items(v.topics(), key = { it.url }) { t ->
            Entry(t.name, icons.Person, t.kind.label) { t.open(v) }
            TopicControls(t)
        }
        val old = v.ids("Following")
        if (old.isNotEmpty())
            item {
                Section("Local names")
                Label(
                    "Older follows match saved videos only. Visit a matching artist, tag or uploader to link the name.",
                    14,
                    Muted,
                )
            }
        items(old) { name ->
            Entry(name, icons.Person, "Saved matches") {
                v.go(if (name in v.tags) "Tag" else "Creator", name)
            }
            Pill("Remove local follow") { v.toggle("Following", name) }
        }
    }
}
