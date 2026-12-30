package dev.r34v.app

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

data class Clip(
    val id: String,
    val title: String,
    val author: String,
    val uri: String,
    val tags: List<String>,
    val art: Int = -1,
    val seconds: Int = 0,
    val thumbnail: String = "",
    val metadata: String = "",
    val credits: VideoCredits? = null,
    val published: Long = 0,
) {
    val site
        get() = linkType(uri) == LinkType.Site

    val sample
        get() = art >= 0

    val remote
        get() = !sample && linkType(uri) == LinkType.Media

    fun source(q: Int) = if (sample) "asset:///reel_${art}_${sampleQuality(q)}.mp4" else uri

    val terms
        get() =
            (listOf(title) + creators + tags + credits?.tags.orEmpty().map { it.name }).distinct()

    val creators
        get() = if (watchPage(uri)) credits?.names.orEmpty() else listOf(author)
}

val samples =
    listOf(
            "Neon Courier • Night Shift|Mira Koi|Cyberpunk|Animation",
            "Beneath the Scarlet Moon|Rin Atelier|Fantasy|Animation",
            "When the Sky Falls|Aoi Films|Night|Music",
            "Unit 07 • First Flight|Hoshi Works|Mecha|3D",
            "Last Train to Shibuya|Mira Koi|Night|Music",
            "Guardian of the Grove|Rin Atelier|Fantasy|Loop",
            "Coastal Overdrive|Drift Club|Racing|3D",
            "The Floating Citadel|Aoi Films|Fantasy|Animation",
            "Orbit • Signal Lost|Hoshi Works|Space|Loop",
        )
        .mapIndexed { i, v ->
            val parts = v.split('|')
            Clip("demo$i", parts[0], parts[1], "", parts.drop(2), i, 16)
        }

internal fun JSONArray.strings() = List(length()) { getString(it) }

internal fun Context.prefs() = getSharedPreferences("library", Context.MODE_PRIVATE)

data class Page(val screen: String, val key: String = "")

class Library(app: Application) : AndroidViewModel(app) {
    private val prefs = app.prefs()

    init {
        SiteNetwork.init(app)
    }

    private val raw = JSONArray(prefs.getString("clips", "[]") ?: "[]")
    private val sessionStore = EncryptedSession(app)
    internal var member by mutableStateOf(MemberClient(store = sessionStore))
    internal var restoring by mutableStateOf(true)
    internal var signedIn by mutableStateOf(false)

    internal fun clearSession(expired: Boolean = true) {
        val previousPage = page
        val previous = member
        signedIn = false
        batchClips = emptyList()
        Downloads.get(getApplication()).pauseMembers()
        previous.forget()
        homeFeed.reset(site())
        searchFeed.reset(site())
        resetDiscovery()
        onlineQuery = ""
        entity = ""
        onlineFilter = SearchFilters()
        images.memoryCache?.clear()
        member = MemberClient(store = sessionStore)
        if (current?.site == true) stopPlayback()
        selected = null
        tab("Home")
        if (expired) {
            if (
                previousPage.screen in privateRoutes &&
                    previousPage.screen !in
                        setOf(
                            "Conversation",
                            "Account saves",
                            "Edit upload",
                            "Report video",
                            "Upload video",
                            "Edit profile",
                        ) &&
                    previousPage.key.isEmpty()
            )
                go(previousPage.screen)
            else if (previousPage.screen == "Following") tab("Following")
            go("Sign in")
            getApplication<Application>().note("Session expired. Sign in again.")
        } else go("Account")
        viewModelScope.launch {
            try {
                previous.logout()
            } catch (_: java.io.IOException) {}
        }
    }

    internal fun openSite(url: String) {
        val destination = routeOf(url)
        if (destination != null) go(destination.screen, destination.key) else openLive(url)
    }

    internal val following = FollowingFeed()
    internal val saves = mutableStateMapOf<String, WebSaves>()
    var queueRun by mutableStateOf(false)
    internal var guest by mutableStateOf(MemberClient())
        private set

    internal val browser
        get() = if (privateSession || !signedIn) guest else member

    internal fun checkedMetadata(c: Clip) = siteId(c.uri)?.let { creditCache[it]?.complete } == true

    val homeFeed = SiteFeed()
    val searchFeed = SiteFeed()
    var exploreOnline by mutableStateOf(prefs.getBoolean("exploreOnline", true))
        private set

    fun chooseExplore(live: Boolean) {
        exploreOnline = live
        if (!privateSession) prefs.edit().putBoolean("exploreOnline", live).apply()
    }

    val exploreFeed = SiteFeed().apply { reset(site("latest-updates/"), "video_viewed_week") }
    private val creditCache = mutableStateMapOf<String, VideoCredits>()
    private val creditSlots = Semaphore(2)

    internal fun resetDiscovery() {
        exploreFeed.reset(site("latest-updates/"), "video_viewed_week")
        creditCache.clear()
        following.reset()
        saves.clear()
    }

    internal fun withCredits(c: Clip): Clip {
        val id = siteId(c.uri) ?: return c
        return c.credited(creditCache[id] ?: c.credits)
    }

    internal suspend fun loadCredits(c: Clip) {
        val id = siteId(c.uri) ?: return
        creditSlots.withPermit {
            if (checkedMetadata(c)) return
            val value = Rule34Video.credits(c.uri) ?: return
            if (!checkedMetadata(c)) rememberCredits(c, value)
        }
    }

    internal fun rememberCredits(c: Clip, value: VideoCredits?) {
        val id = siteId(c.uri) ?: return
        if (value == null) return
        if (creditCache.size >= 300 && id !in creditCache)
            creditCache.remove(creditCache.keys.first())
        creditCache[id] = value
        if (privateSession) return
        val index = userClips.indexOfFirst { siteId(it.uri) == id }
        if (index >= 0 && userClips[index].credits != value) {
            userClips[index] = userClips[index].credited(value)
            persist()
        }
    }

    val images by lazy { covers(app) }
    var online by mutableStateOf(prefs.getBoolean("sourceOnline", true))
        private set

    internal var onlineFilter by mutableStateOf(SearchFilters())
    internal var batchClips by mutableStateOf<List<Clip>>(emptyList())
    var onlineQuery by mutableStateOf("")
    var stream by mutableStateOf<Variant?>(null)
    var playingInfo by mutableStateOf<VideoInfo?>(null)
    var selected: Clip? by mutableStateOf(null)
    var requestedPosition: Long? = null

    fun chooseSource(native: Boolean) {
        if (!native) entity = ""
        online = native
        if (!privateSession) prefs.edit().putBoolean("sourceOnline", native).apply()
    }

    fun find(key: String): Clip? =
        (userClips.firstOrNull { it.id == key }
                ?: samples.firstOrNull { it.id == key }
                ?: current?.takeIf { it.id == key }
                ?: selected?.takeIf { it.id == key }
                ?: homeFeed.rows.firstOrNull { it.id == key }
                ?: searchFeed.rows.firstOrNull { it.id == key }
                ?: exploreFeed.rows.firstOrNull { it.id == key }
                ?: following.rows.firstOrNull { it.id == key })
            ?.let(::withCredits)

    fun keepAll(clips: List<Clip>) {
        val existing = userClips.map { it.id }.toSet()
        val new =
            clips
                .filter { it.site && it.id !in existing }
                .distinctBy { it.id }
                .map { withCredits(it).copy(thumbnail = storedPoster(it.thumbnail)) }
        if (new.isNotEmpty()) {
            userClips.addAll(0, new)
            persist()
        }
    }

    fun keep(rawClip: Clip) {
        val clip = withCredits(rawClip)
        if (!clip.site) return
        val index = userClips.indexOfFirst { it.id == clip.id }
        if (index < 0) {
            userClips.add(0, clip.copy(thumbnail = storedPoster(clip.thumbnail)))
            persist()
        } else {
            refreshCovers(listOf(clip))
            rememberCredits(clip, clip.credits)
        }
    }

    fun refreshCovers(clips: List<Clip>) {
        if (privateSession || userClips.isEmpty()) return
        val covers = clips.associate { it.id to storedPoster(it.thumbnail) }
        var changed = false
        for (i in userClips.indices) {
            val existing = userClips[i]
            val poster = covers[existing.id] ?: continue
            if (existing.site && poster.isNotEmpty() && poster != existing.thumbnail) {
                userClips[i] = existing.copy(thumbnail = poster)
                changed = true
            }
        }
        if (changed) persist()
    }

    fun card(clip: Clip): Clip =
        withCredits(
            userClips
                .firstOrNull { it.site && siteId(it.uri) == clip.id }
                ?.let {
                    it.copy(
                        thumbnail = clip.thumbnail.ifBlank { it.thumbnail },
                        seconds = clip.seconds,
                        metadata = clip.metadata,
                    )
                }
                ?.credited(clip.credits) ?: clip
        )

    val userClips = mutableStateListOf<Clip>()
    val settings = mutableStateMapOf<String, Boolean>()
    val lists = mutableStateMapOf<String, List<String>>()
    val positions = mutableStateMapOf<String, Long>()
    val marks = mutableStateMapOf<String, Long>()
    val stack = mutableStateListOf(Page("Home"))
    var accepted by mutableStateOf(prefs.getBoolean("accepted", false))
    var hidden by mutableStateOf(prefs.getBoolean("setting:Require unlock", false))
    var privateSession by mutableStateOf(false)
        private set

    fun privateMode(on: Boolean) {
        privateSession = on
        guest = MemberClient()
        val screen = page
        tab("Home")
        if (screen.screen == "Privacy & safety") go(screen.screen)
        stopPlayback()
        selected = null
        batchClips = emptyList()
        dialog = null
        images.memoryCache?.clear()
        online = prefs.getBoolean("sourceOnline", true)
        exploreOnline = prefs.getBoolean("exploreOnline", true)
        query = ""
        includes = emptySet()
        excludes = emptySet()
        Diagnostics.paused = on
        homeFeed.reset(site())
        searchFeed.reset(site())
        resetDiscovery()
        onlineQuery = ""
        entity = ""
        onlineFilter = SearchFilters()
    }

    var shared by mutableStateOf("")
    var dialog by mutableStateOf<Page?>(null)
    var query by mutableStateOf("")
    var includes by mutableStateOf(setOf<String>())
    var excludes by mutableStateOf(setOf<String>())
    var entity by mutableStateOf("")
    var searchRequest by mutableIntStateOf(0)
    var sort by mutableStateOf("For you")
    var randomOrder by mutableStateOf(emptyList<String>())
    var current by mutableStateOf<Clip?>(null)
        private set

    fun stopPlayback() {
        queueRun = false
        current = null
        showPlayer = false
        stream = null
        playingInfo = null
        fullscreen = false
    }

    var showPlayer by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var playbackRequest by mutableIntStateOf(0)
    var qualityPosition by mutableLongStateOf(0)
    var seekTo by mutableLongStateOf(0)
    var speed by mutableFloatStateOf(prefs.getFloat("speed", 1f))
    var quality by mutableIntStateOf(prefs.getInt("quality", 720))
    var quota by mutableIntStateOf(quotaChoice(prefs.getInt("quota", 10)))
    val page
        get() = stack.last()

    val all
        get() =
            userClips.toList() +
                if (BuildConfig.DEBUG && enabled("Sample reels")) samples else emptyList()

    val catalog
        get() = all.filterNot(::muted)

    val tags
        get() = catalog.flatMap { it.tags }.distinct().sorted()

    init {
        viewModelScope.launch {
            val currentClient = member
            val restored =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    currentClient.restore()
                }
            if (member === currentClient) signedIn = restored
            restoring = false
        }
        for (i in 0 until raw.length()) {
            val x = raw.getJSONObject(i)
            userClips.add(
                Clip(
                        x.getString("id"),
                        x.getString("name"),
                        if (watchPage(x.getString("url"))) "" else x.getString("author"),
                        x.getString("url"),
                        x.getJSONArray("tags").strings(),
                        seconds = x.optInt("seconds"),
                        thumbnail = storedPoster(x.optString("poster")),
                    )
                    .credited(readCredits(x.optJSONObject("credits")))
            )
        }
        prefs.all.forEach { (key, value) ->
            when {
                key.startsWith("setting:") -> settings[key.drop(8)] = value as Boolean
                key.startsWith("list:") -> lists[key.drop(5)] = JSONArray(value as String).strings()
                key.startsWith("pos:") -> positions[key.drop(4)] = value as Long
                key.startsWith("mark:") -> marks[key.drop(5)] = value as Long
            }
        }
    }

    fun enabled(key: String) =
        settings[key]
            ?: (key in
                setOf(
                    "Sample reels",
                    "Wi-Fi only",
                    "Pause on low battery",
                    "Resume playback",
                    "Secure screen",
                    "Hide on background",
                    "Blur artwork",
                ))

    fun set(key: String, value: Boolean) {
        settings[key] = value
        prefs.edit().putBoolean("setting:$key", value).apply()
    }

    fun accept(samples: Boolean, browse: Boolean = false) {
        chooseSource(browse)
        set("Sample reels", samples)
        if (samples && BuildConfig.DEBUG) set("Blur artwork", false)
        accepted = true
        prefs.edit().putBoolean("accepted", true).apply()
    }

    fun go(name: String, value: String = "") {
        dialog = null
        if (page != Page(name, value)) stack.add(Page(name, value))
    }

    fun tab(name: String) {
        stack.clear()
        stack.add(Page(name))
        dialog = null
    }

    fun ids(key: String) = lists[key].orEmpty()

    fun clips(key: String) = ids(key).mapNotNull { id -> catalog.firstOrNull { it.id == id } }

    fun save(key: String, values: List<String>) {
        if (
            key in listOf("Favourites", "History", "Queue", "Watch later", "Bookmarks") ||
                key.startsWith("playlist:")
        )
            values
                .filter { it.startsWith("r34v-") && it !in ids(key) }
                .forEach { id -> find(id)?.let { keep(it) } }
        lists[key] = values.distinct()
        prefs.edit().putString("list:$key", JSONArray(lists[key]).toString()).apply()
    }

    fun toggle(key: String, id: String) =
        save(key, if (id in ids(key)) ids(key) - id else listOf(id) + ids(key))

    fun playlist(name: String, id: String?) {
        val k = "playlist:$name"
        save(k, listOfNotNull(id) + ids(k))
    }

    fun removeList(key: String) {
        lists.remove(key)
        prefs.edit().remove("list:$key").apply()
    }

    fun add(title: String, uri: String, labels: String, duration: Int = 0): Clip {
        val author =
            when (linkType(uri)) {
                LinkType.Site -> "Rule34Video"
                LinkType.Media -> Uri.parse(uri).host.orEmpty()
                else -> "On this device"
            }
        val c =
            Clip(
                UUID.randomUUID().toString(),
                title.ifBlank { author },
                author,
                uri,
                labels.split(',').map(String::trim).filter(String::isNotBlank).distinct(),
                seconds = duration,
            )
        userClips.add(0, c)
        persist()
        return c
    }

    fun edit(c: Clip, title: String, tags: String) {
        val index = userClips.indexOfFirst { it.id == c.id }
        if (index < 0) return
        val updated =
            c.copy(
                title = title.trim(),
                tags = tags.split(',').map(String::trim).filter(String::isNotBlank).distinct(),
            )
        userClips[index] = updated
        if (current?.id == c.id) current = updated
        persist()
    }

    private fun persist() {
        val array = JSONArray()
        userClips.forEach { c ->
            array.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", c.title)
                    .put("author", c.author)
                    .put("credits", c.credits?.json())
                    .put("url", c.uri)
                    .put("tags", JSONArray(c.tags))
                    .put("seconds", c.seconds)
                    .put("poster", storedPoster(c.thumbnail))
            )
        }
        prefs.edit().putString("clips", array.toString()).apply()
    }

    fun forget(c: Clip) {
        lists.toMap().forEach { (key, items) -> if (c.id in items) save(key, items - c.id) }
        positions.remove(c.id)
        marks.remove(c.id)
        prefs.edit().remove("pos:" + c.id).remove("mark:" + c.id).apply()
        userClips.removeAll { it.id == c.id }
        persist()
    }

    fun openLive(url: String) {
        when {
            watchPage(url) ->
                play(
                    userClips.firstOrNull { it.uri == url }
                        ?: Clip(siteId(url)!!, "Rule34Video", "", url, emptyList())
                )
            routeOf(url) != null -> openSite(url)
            catalogUrl(url) -> {
                chooseSource(true)
                homeFeed.reset(url)
                tab("Home")
            }
            else -> dialog = Page("Website", url)
        }
    }

    fun play(c: Clip, at: Long? = null) {
        if (c.id !in ids("Queue")) queueRun = false
        if (c.site) {
            val db = Downloads.get(getApplication())
            if (db.transfers.value[c.id]?.phase != Phase.Ready || db.local(c.id) == null) {
                if (!watchPage(c.uri)) {
                    openLive(c.uri)
                    return
                }
                requestedPosition = at
                selected = c
                dialog = Page("Opening video", c.id)
                return
            }
        }
        begin(c, at)
    }

    var shortPlayback by mutableStateOf(false)

    fun begin(c: Clip, at: Long?, info: VideoInfo? = null, variant: Variant? = null) {
        dialog = null
        shortPlayback =
            homeFeed.start.contains("duration_to=60") && homeFeed.rows.any { it.id == c.id }
        playingInfo = info
        stream = variant
        seekTo =
            at
                ?: if (enabled("Resume playback") && !privateSession && enabled("Watch history"))
                    positions[c.id] ?: 0L
                else 0L
        playbackRequest++
        current = c
        if (c.site && c.thumbnail.isNotEmpty()) refreshCovers(listOf(c))
        showPlayer = true
    }

    fun record(c: Clip, position: Long, total: Long) {
        if (privateSession || !enabled("Watch history") || position < 500) return
        val resume = if (total > 0 && position >= total - 500) 0L else position
        positions[c.id] = resume
        prefs.edit().putLong("pos:" + c.id, resume).apply()
        if (ids("History").firstOrNull() != c.id) save("History", listOf(c.id) + ids("History"))
    }

    fun mark(c: Clip, pos: Long) {
        marks[c.id] = pos
        prefs.edit().putLong("mark:" + c.id, pos).apply()
        save("Bookmarks", listOf(c.id) + ids("Bookmarks"))
    }

    fun clearHistory() {
        val e = prefs.edit()
        positions.keys.forEach { e.remove("pos:$it") }
        e.apply()
        positions.clear()
        save("History", emptyList())
    }

    fun hide() {
        hidden = true
        showPlayer = false
        fullscreen = false
        dialog = null
        current = null
        selected = null
        stream = null
        playingInfo = null
        if (privateSession) {
            guest = MemberClient()
            batchClips = emptyList()
            entity = ""
            onlineFilter = SearchFilters()
            onlineQuery = ""
            homeFeed.reset(site())
            searchFeed.reset(site())
            resetDiscovery()
            images.memoryCache?.clear()
            query = ""
            includes = emptySet()
            excludes = emptySet()
            tab("Home")
        }
    }

    fun saveSearch() {
        val x =
            JSONObject()
                .put("query", query)
                .put("include", JSONArray(includes))
                .put("exclude", JSONArray(excludes))
        save("Searches", listOf(x.toString()) + ids("Searches"))
    }

    fun results(): List<Clip> {
        val found = catalog.filter { matchesQuery(it.terms, query, includes, excludes) }
        val sources = topics()
        fun score(c: Clip) =
            sources.count(c::matchesSource) + c.terms.count { it in ids("Following") }
        return when (sort) {
            "Following first" -> found.sortedByDescending(::score)
            "Longest" -> found.sortedByDescending { it.seconds }
            "A–Z" -> found.sortedBy { it.title.lowercase() }
            "Random" -> {
                val order = randomOrder.withIndex().associate { it.value to it.index }
                found.sortedBy { order[it.id] ?: -1 }
            }
            "For you" ->
                found.sortedByDescending { c -> score(c) + if (c.id in ids("Favourites")) 1 else 0 }
            else -> found
        }
    }

    fun storePreferences() {
        prefs
            .edit()
            .putInt("quota", quota)
            .putInt("quality", quality)
            .putFloat("speed", speed)
            .apply()
    }
}
