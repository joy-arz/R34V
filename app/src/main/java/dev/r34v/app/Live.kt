package dev.r34v.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl

class SiteFeed {
    val rows = mutableStateListOf<Clip>()
    private val seen = mutableSetOf<String>()
    private val ids = mutableSetOf<String>()
    var scroll by mutableStateOf(LazyListState())
    var start by mutableStateOf(site())
    var sort by mutableStateOf("")
    var next by mutableStateOf<String?>(site())
    var error by mutableStateOf("")
    var version by mutableIntStateOf(0)
    var tries by mutableIntStateOf(0)
    var emptyPages by mutableIntStateOf(0)

    fun reset(url: String, order: String = "") {
        version++
        start = url
        sort = order
        rows.clear()
        emptyPages = 0
        seen.clear()
        ids.clear()
        scroll = LazyListState()
        error = ""
        next = withSort(url, order)
    }

    suspend fun advance(url: String, expected: Int, v: Library) {
        if (next != url || version != expected) return
        try {
            val page =
                if (v.signedIn && !v.privateSession) {
                    val doc = v.member.page(url)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                        Rule34Video.parseListing(url, doc)
                    }
                } else Rule34Video.list(url)
            if (version != expected || next != url) return
            seen.add(url)
            val added = page.videos.filter { ids.add(it.id) }
            rows.addAll(added)
            v.refreshCovers(added)
            emptyPages = if (added.isEmpty()) emptyPages + 1 else 0
            next = page.next?.takeUnless { it in seen }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOut) {
            if (expected == version && v.signedIn && !v.privateSession) v.clearSession()
        } catch (e: Exception) {
            if (expected == version) error = sourceMessage(e)
        }
    }
}

@Composable
fun SourceBar(v: Library) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val explore = v.page.screen == "Explore"
        val online = if (explore) v.exploreOnline else v.online
        fun choose(value: Boolean) {
            if (explore) v.chooseExplore(value) else v.chooseSource(value)
        }
        Pill("Rule34Video", online) { choose(true) }
        Pill("My videos", !online) { choose(false) }
        if (v.page.screen == "Home" && online) {
            val feed = v.homeFeed
            val personalized = feed.start.startsWith(site("for-you/"))
            val short = feed.start.contains("duration_to=60")
            val label =
                when {
                    personalized -> "For you"
                    short -> "Short loops"
                    feed.start.substringBefore("?") == site() -> "Home"
                    else -> "Browse"
                }
            Choice(
                label,
                label,
                mapOf("Home" to "Home", "For you" to "For you", "Short loops" to "Short loops"),
            ) {
                feed.reset(
                    when (it) {
                        "For you" -> site("for-you/")
                        "Short loops" -> site("latest-updates/?duration_to=60")
                        else -> site()
                    }
                )
            }
        }
    }
}

@Composable
fun NativeFeed(v: Library, search: Boolean, explore: Boolean = false) {
    val feed = if (explore) v.exploreFeed else if (search) v.searchFeed else v.homeFeed
    val focus = LocalFocusManager.current
    val state = feed.scroll
    val version = feed.version
    val showResults = !search || feed.start != site()
    var filters by remember { mutableStateOf(false) }
    var editing by remember(v.searchRequest) { mutableStateOf(search && !showResults) }
    val personalized = feed.start.startsWith(site("for-you/"))
    fun submit() {
        if (v.entity.isNotEmpty() && search) {
            focus.clearFocus()
            return
        }
        if (v.onlineQuery.isBlank() && v.onlineFilter == SearchFilters()) return
        filters = false
        editing = false
        focus.clearFocus()
        feed.reset(v.onlineFilter.address(v.onlineQuery))
    }
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
        if (search) {
            val request = remember { FocusRequester() }
            OutlinedTextField(
                v.onlineQuery,
                {
                    v.onlineQuery = it.take(200)
                    editing = true
                },
                Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .focusRequester(request),
                placeholder = { Label("Search Rule34Video", 15, Muted) },
                singleLine = true,
                shape = Shape12,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submit() }),
                trailingIcon = {
                    Row {
                        Tool(
                            icons.Tune,
                            "Filters",
                            if (v.onlineFilter == SearchFilters()) Paper else Tint,
                        ) {
                            focus.clearFocus()
                            v.entity = ""
                            filters = !filters
                            editing = false
                        }
                        Tool(icons.Search, "Submit search", Tint) { submit() }
                    }
                },
            )
            LaunchedEffect(Unit) {
                if (!showResults || v.entity.isNotEmpty()) request.requestFocus()
            }
            if (!filters)
                Strip {
                    for ((kind, label) in
                        mapOf(
                            "" to "Videos",
                            "model" to "Artists",
                            "tag" to "Tags",
                            "member" to "Uploaders",
                            "cat" to "Categories",
                        )) {
                        Pill(label, v.entity == kind) {
                            v.entity = kind
                            if (kind.isEmpty() && v.onlineQuery.isNotBlank()) submit()
                        }
                    }
                }
            if (v.entity.isNotEmpty()) {
                EntityResults(v)
                return@Column
            }
        }
        if (search && filters) {
            SearchOptions(v) { submit() }
            return@Column
        }
        if (search && editing) {
            Suggestions(v) { submit() }
            return@Column
        }
        if (!showResults) return@Column
        val sorts =
            if (explore)
                listOf(
                    "This week" to "video_viewed_week",
                    "Today" to "video_viewed_today",
                    "This month" to "video_viewed_month",
                    "All time" to "video_viewed",
                    "Newest" to "",
                    "Top rated" to "rating",
                    "Random" to "pseudo_rand",
                )
            else
                listOf((if (search) "Relevant" else "Newest") to "") +
                    (if (search) listOf("Newest" to "post_date") else emptyList()) +
                    listOf(
                        "Most viewed" to "video_viewed",
                        "Top rated" to "rating",
                        "Longest" to "duration",
                        "Random" to "pseudo_rand",
                    )
        LazyColumn(
            Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        ) {
            if (explore)
                item("directories") {
                    Strip {
                        Pill("Artists", image = icons.Palette) { v.go("Top artists") }
                        Pill("Tags", image = icons.Tag) { v.go("Tag dictionary") }
                        Pill("Categories") { v.go("Categories") }
                        Pill("Characters") { v.go("Top characters") }
                        Pill("Playlists") { v.go("Public playlists") }
                        Pill("Community") { v.go("Community") }
                        Pill("Saved searches") { v.go("Saved searches") }
                        Pill("All directories") { v.go("Website") }
                    }
                    Section(
                        when (feed.sort) {
                            "" -> "Newest videos"
                            "pseudo_rand" -> "Random videos"
                            "rating" -> "Top rated videos"
                            else -> "Popular videos"
                        }
                    )
                }
            item("sorts") {
                Strip {
                    Tool(icons.Refresh, "Refresh videos") { feed.reset(feed.start, feed.sort) }
                    if (feed.rows.isNotEmpty()) BatchEntry(feed.rows, true)
                    if (!personalized) {
                        val kind = feed.start.toHttpUrl().queryParameter("flag1").orEmpty()
                        Choice(contentTypes[kind] ?: "Type", kind, contentTypes) { t ->
                            if (search) v.onlineFilter = v.onlineFilter.copy(type = t)
                            feed.reset(typedUrl(feed.start, t), feed.sort)
                        }
                    }

                    if (!personalized) {
                        val orders = sorts.associate { it.second to it.first }
                        Choice(orders[feed.sort] ?: "Sort", feed.sort, orders) {
                            feed.reset(feed.start, it)
                        }
                        if (search) SaveLiveSearch(v)
                    }
                }
            }
            if (personalized)
                item {
                    if (!v.signedIn || v.privateSession)
                        Label(
                            "Guest recommendations · Sign in and leave private mode for your feed",
                            14,
                            Muted,
                        )
                    else Label("Your recommendations", 16, bold = true)
                }

            items(feed.rows, key = { it.id }) { raw ->
                val c = v.card(raw)
                LiveCard(c) {
                    if (personalized && v.signedIn && !v.privateSession) Feedback(c, v, feed)
                }
            }
            item("status") {
                when {
                    feed.error.isNotEmpty() -> {
                        Label(feed.error, 15, Muted, mod = Modifier.padding(vertical = 12.dp))
                        Entry("Connection test", icons.Wifi) { v.go("Connection") }
                        Primary("Retry") {
                            feed.error = ""
                            feed.tries++
                        }
                    }
                    feed.next != null && feed.emptyPages >= 3 ->
                        Primary("Continue loading") { feed.emptyPages = 0 }
                    feed.next != null ->
                        Box(
                            Modifier.fillMaxWidth().padding(26.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(28.dp),
                                color = Red,
                                strokeWidth = 3.dp,
                            )
                        }
                    feed.rows.isEmpty() -> Label("No videos found. Try another search.", 15, Muted)
                    else -> Label("End of results", 14, Muted)
                }
            }
        }
        // Only one in-flight request per cursor. Leaving the screen cancels it.
        val upcoming = feed.next
        val closeToEnd by
            remember(state) {
                derivedStateOf {
                    val layout = state.layoutInfo
                    feed.rows.isEmpty() ||
                        (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                            layout.totalItemsCount - 4
                }
            }
        if (
            !v.restoring &&
                upcoming != null &&
                feed.error.isEmpty() &&
                closeToEnd &&
                feed.emptyPages < 3
        )
            LaunchedEffect(version, upcoming, feed.tries) { feed.advance(upcoming, version, v) }
    }
}

@Composable
fun SiteAction(c: Clip, download: Boolean, save: (Variant, String) -> Unit) {
    val v = LocalLibrary.current
    var attempt by remember { mutableIntStateOf(0) }
    var info by remember {
        mutableStateOf(if (download && v.current?.id == c.id) v.playingInfo else null)
    }
    var failure by remember { mutableStateOf("") }
    var chosen by remember { mutableIntStateOf(0) }
    LaunchedEffect(c.id, attempt) {
        try {
            val detail =
                info
                    ?: if (v.signedIn && !v.privateSession) {
                        val doc = v.member.page(c.uri)
                        v.saves[c.uri] = doc.webSaves()
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            Rule34Video.parseVideo(c.uri, doc.outerHtml())
                        }
                    } else Rule34Video.resolve(c.uri)
            v.rememberCredits(c, detail.credits)
            if (download)
                chosen =
                    detail.downloads
                        .indexOf(preferredVariant(detail.downloads, v.quality))
                        .coerceAtLeast(0)
            info = detail
            if (!download) {
                val best =
                    preferredVariant(detail.streams, v.quality)
                        ?: detail.streams.firstOrNull()
                        ?: throw SiteError("This video has no supported stream.")
                v.begin(
                    c.copy(
                            tags = c.tags.ifEmpty { detail.tags },
                            thumbnail = c.thumbnail.ifBlank { detail.thumbnail },
                            title =
                                if (c.title == "Rule34Video") detail.title.ifBlank { c.title }
                                else c.title,
                        )
                        .credited(detail.credits),
                    v.requestedPosition,
                    detail,
                    best,
                )
            } else if (detail.downloads.isEmpty())
                throw SiteError(
                    "Only a streaming playlist is available. No direct video file was found."
                )
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOut) {
            if (v.signedIn) v.clearSession()
            failure = "Sign in to view this video."
        } catch (e: Exception) {
            failure = sourceMessage(e)
        }
    }
    val options = info?.downloads.orEmpty()
    when {
        failure.isNotEmpty() -> {
            Label(failure, 15, Muted)
            Primary("Retry") {
                failure = ""
                info = null
                attempt++
            }
        }
        download && options.isNotEmpty() -> {
            options.forEachIndexed { i, option ->
                Entry(
                    option.label,
                    if (i == chosen) icons.RadioButtonChecked else icons.RadioButtonUnchecked,
                    if (option.downloadOnly) "Site download" else "Direct video file",
                ) {
                    chosen = i
                }
            }
            Preference("Wi-Fi only")
            Label("Save only videos you have permission to keep.", 14, Muted)
            Primary("Download") {
                save(options[chosen], c.thumbnail.ifBlank { info?.thumbnail.orEmpty() })
            }
        }
        else ->
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp), color = Red)
    }
}
