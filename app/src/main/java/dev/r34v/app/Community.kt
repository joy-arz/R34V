package dev.r34v.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.nodes.Document

internal class MemberLoad(val v: Library, val page: Page, val scope: CoroutineScope) {
    val client = v.browser
    val pages = mutableStateListOf<MemberPage>()
    var filter by mutableStateOf("")
    var commentOrder by mutableStateOf("Threaded")
    var loading by mutableStateOf(false)
    var sending by mutableStateOf(false)
    var error by mutableStateOf("")
    var next by mutableStateOf<String?>(null)
    private val seen = mutableSetOf<String>()
    var emptyPages by mutableIntStateOf(0)
    private var first = ""
    private var pending: Job? = null
    private val ctx: android.content.Context = v.getApplication()

    fun refresh(start: String = first) {
        pending?.cancel()
        first = start
        pages.clear()
        seen.clear()
        emptyPages = 0
        loading = false
        next = start
        advance()
    }

    private fun expire() {
        if (v.member === client && v.signedIn) {
            v.clearSession()
            ctx.note("Your session ended. Sign in again.")
        } else error = "Sign in to view this page."
    }

    fun advance() {
        val url = next ?: return
        if (url in seen || loading) return
        loading = true
        error = ""
        pending =
            scope.launch {
                try {
                    val part =
                        withContext(Dispatchers.IO) {
                            if (page.screen == "My playlists")
                                MemberPage(Document(url), client.playlists())
                            else if (
                                page.screen == "Tagging leaderboard" ||
                                    (page.screen == "Tag dictionary" &&
                                        url.startsWith(site("tag_wiki.php?")))
                            )
                                client.directory(url, page.screen)
                            else parseMemberPage(client.page(url), page.screen)
                        }
                    seen += url
                    val ids = pages.flatMap { it.clips }.map { it.id }.toSet()
                    val authors = pages.flatMap { it.links }.map { it.url }.toSet()
                    val comments = pages.flatMap { it.comments }.map { it.id }.toSet()
                    val fresh =
                        part.copy(
                            links = part.links.filterNot { it.url in authors },
                            comments = part.comments.filterNot { it.id in comments },
                            clips = part.clips.filterNot { it.id in ids },
                        )
                    v.refreshCovers(fresh.clips)
                    pages += fresh
                    emptyPages =
                        if (
                            fresh.clips.isEmpty() &&
                                fresh.comments.isEmpty() &&
                                fresh.links.isEmpty()
                        )
                            emptyPages + 1
                        else 0
                    next = part.next?.takeUnless { it in seen }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: SignedOut) {
                    expire()
                } catch (e: Exception) {
                    error = sourceMessage(e)
                } finally {
                    if (isActive) loading = false
                }
            }
    }

    fun send(success: String, back: Boolean = false, action: suspend MemberClient.() -> Unit) {
        if (sending) return
        if (v.privateSession) {
            ctx.note("Leave private mode to change your account.")
            return
        }
        if (!v.signedIn) {
            v.go("Sign in")
            return
        }
        sending = true
        scope.launch {
            try {
                client.action()
                ctx.note(success)
                if (back && v.stack.size > 1) v.stack.removeAt(v.stack.lastIndex) else refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOut) {
                expire()
            } catch (e: Exception) {
                ctx.note(
                    if (e is SiteError) sourceMessage(e)
                    else "Couldn’t confirm the change. Refresh before trying again."
                )
            } finally {
                sending = false
            }
        }
    }
}

@Composable
internal fun MemberScreen(page: Page) {
    val v = LocalLibrary.current
    if (v.restoring) {
        CircularProgressIndicator(color = Red)
        return
    }
    val screen = page.screen
    if (
        v.privateSession &&
            (screen in privateRoutes ||
                screen in accessForms ||
                screen == "Account" ||
                page.key.startsWith(site("my/")))
    ) {
        MemberColumn {
            Section("Private session")
            Label("Account information and actions are hidden.", 15, Muted)
            Primary("Leave private mode") { v.privateMode(false) }
            Entry("Settings", icons.Settings) { v.go("Settings") }
        }
        return
    }
    when {
        screen == "Account" || screen in accessForms && v.signedIn -> {
            Account()
            return
        }
        screen in accessForms -> {
            Access(screen)
            return
        }
        (screen in privateRoutes || page.key.startsWith(site("my/"))) && !v.signedIn -> {
            MemberColumn { SignInGate() }
            return
        }
        screen == "Tag review" -> {
            ReviewScreen(v)
            return
        }
        screen == "Activity" || screen == "Announcements" -> {
            ActivityScreen(v, screen == "Activity")
            return
        }
        screen == "Tag details" -> {
            MemberColumn { Wiki(page.key) }
            return
        }
        screen == "Compare tags" -> {
            CompareTags()
            return
        }
    }
    val scope = rememberCoroutineScope()
    val data = remember { MemberLoad(v, page, scope) }
    val list = rememberLazyListState()
    val url = page.key.ifBlank { site((privateScreens[screen] ?: directories[screen]).orEmpty()) }
    LaunchedEffect(url) { data.refresh(url) }
    val first = data.pages.firstOrNull()
    val bottom by remember {
        derivedStateOf {
            (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >=
                list.layoutInfo.totalItemsCount - 3
        }
    }
    if (bottom && data.emptyPages < 3 && data.next != null && !data.loading && data.error.isBlank())
        LaunchedEffect(data.next) { data.advance() }

    Column(Modifier.widthIn(max = 680.dp).fillMaxSize().imePadding()) {
        if (data.sending) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
        ) {
            if (screen == "Subscriptions")
                item {
                    Pill("Refresh subscriptions") {
                        v.following.reset()
                        data.refresh()
                    }
                }
            if (screen == "Community") item { CommunitySearch(data) }
            if (screen == "Tagging leaderboard")
                item {
                    var current by remember { mutableStateOf("week") }
                    Strip {
                        for ((code, label) in
                            mapOf(
                                "week" to "This week",
                                "month" to "This month",
                                "all" to "All time",
                            )) {
                            Pill(label, current == code) {
                                current = code
                                data.refresh(site("review/leaderboard/?period=$code"))
                            }
                        }
                    }
                }
            if (screen == "My playlists") item { NewPlaylist(data) }
            if (first != null) {
                val doc = first.document
                item {
                    DirectoryFilter(data, doc)
                    when (screen) {
                        "Member",
                        "My profile" -> Profile(data, doc)
                        "Account saves" -> AccountSaves(data, doc)
                        "Comments" -> CommentHeader(data, doc)
                        "Report video" -> Report(data, doc)
                        "Edit profile" -> {
                            ProfileEditor(data, doc)
                            AccountChanges(data, doc)
                        }
                        "My uploads" -> Publishing(data, doc)
                        "Upload video",
                        "Edit upload" -> UploadForm(data, doc)
                        "Conversation" ->
                            Label(
                                doc.caption(
                                        ".ma-chat__who h1,.ma-chat__name,.ma-hero h1,.ma-card__h"
                                    )
                                    .ifBlank { "Messages" },
                                18,
                                bold = true,
                            )
                        "Top contributors" ->
                            Label("Members featured for their tagging contributions", 15, Muted)
                        "Member videos" ->
                            Entry(
                                doc.caption(".ma-hero__id h1").ifBlank { "Uploader profile" },
                                icons.Person,
                                "View profile and subscriptions",
                            ) {
                                v.go("Member", url.removeSuffix("videos/"))
                            }
                        "Member playlists",
                        "Member favorites" -> Label(doc.caption(".ma-hero__id h1"), 17, bold = true)
                        "Artist",
                        "Category",
                        "Character" -> IndexProfile(data, doc)
                        "Online playlist" -> OnlineListOptions(data, doc)
                    }
                }
                if (screen == "My uploads")
                    for (part in data.pages) {
                        val existing = part.clips.map { it.id.removePrefix("r34v-") }.toSet()
                        items(
                            part.document.select("[data-rdm-item][data-id]").filter {
                                it.attr("data-id") !in existing
                            }
                        ) {
                            Label(it.caption(".ma-v__t,.title,h3"), 16, bold = true)
                            UploadOptions(data, part.document, it.attr("data-id"))
                        }
                    }
                if (
                    screen in
                        setOf(
                            "Online playlist",
                            "Favorites",
                            "Watch later online",
                            "Website history",
                            "Member videos",
                            "Member favorites",
                            "Category",
                            "Character",
                        )
                )
                    item { OnlineCollection(data) }
                if (screen in videoLists || screen == "Related videos")
                    item { BatchEntry(data.pages.flatMap { it.clips }) }
                if (screen == "Comments") {
                    val docs =
                        data.pages
                            .flatMap { part -> part.comments.map { it.id to part.document } }
                            .toMap()
                    val ordered =
                        orderedComments(
                            data.pages
                                .flatMap { it.comments }
                                .filterNot { it.id in v.ids("Hidden comments") },
                            data.commentOrder,
                        )
                    items(ordered, key = { "comment-" + it.id }) { comment ->
                        CommentItem(data, comment, docs.getValue(comment.id))
                    }
                }
                for (part in data.pages) {
                    items(
                        part.links.filterNot { screen !in privateRoutes && v.suppressed(it.title) },
                        key = { "url-" + it.url },
                    ) { row ->
                        if (row.screen == "Anonymous") {
                            Label(row.title, 16, bold = true, mod = Modifier.padding(top = 10.dp))
                            Label(row.detail, 14, Muted, mod = Modifier.padding(bottom = 10.dp))
                        } else
                            Entry(
                                row.title,
                                when (row.screen) {
                                    "Member" -> icons.Person
                                    "Conversation" -> icons.MailOutline
                                    "Online playlist" -> icons.LibraryMusic
                                    else -> icons.Tag
                                },
                                row.detail,
                            ) {
                                if (row.screen == "Browse")
                                    when (screen) {
                                        "Categories" -> v.go("Category", row.url)
                                        "Top artists" -> v.go("Artist", row.url)
                                        "Top characters" -> v.go("Character", row.url)
                                        "Tag dictionary" -> v.go("Tag details", row.url)
                                        else -> v.openLive(row.url)
                                    }
                                else v.go(row.screen, row.url)
                            }
                        if (
                            screen == "Subscriptions" &&
                                row.screen in
                                    setOf("Member", "Artist", "Online playlist", "Category")
                        )
                            UnsubscribeRow(data, row)
                    }
                    items(part.paragraphs) {
                        Label(it, 16, mod = Modifier.padding(vertical = 8.dp))
                    }
                    items(
                        part.clips.filter { it.title.contains(data.filter, true) }.map(v::card),
                        key = { "clip-" + it.id },
                    ) { clip ->
                        LiveCard(clip, true) {
                            if (screen == "My uploads")
                                UploadOptions(data, part.document, clip.id.removePrefix("r34v-"))
                            if (
                                url.startsWith(site("my/")) &&
                                    screen in
                                        setOf("Online playlist", "Favorites", "Watch later online")
                            )
                                Column {
                                    Strip {
                                        Pill("Save on device", image = icons.BookmarkBorder) {
                                            v.selected = clip
                                            v.dialog = Page("Save", clip.id)
                                        }
                                        RemoveSave(data, clip)
                                    }
                                    if (screen == "Online playlist") MoveClip(data, clip)
                                }
                        }
                    }
                }
                if (screen == "Conversation") item { MessageComposer(data, doc) }
                if (
                    !data.loading &&
                        data.error.isBlank() &&
                        data.pages.all {
                            it.links.isEmpty() &&
                                it.clips.isEmpty() &&
                                it.paragraphs.isEmpty() &&
                                it.comments.isEmpty()
                        } &&
                        screen !in
                            setOf(
                                "Report video",
                                "Account saves",
                                "Edit profile",
                                "Member",
                                "My profile",
                                "Conversation",
                                "Artist",
                                "Character",
                                "Upload video",
                                "Edit upload",
                            )
                ) {
                    item {
                        Label(
                            when (screen) {
                                "Comments" -> "No visible comments."
                                "My playlists" -> "You haven’t created a playlist yet."
                                "Community" -> "No members found."
                                else -> "No visible entries. This list may be private or empty."
                            },
                            15,
                            Muted,
                            mod = Modifier.padding(vertical = 16.dp),
                        )
                    }
                }
            }
            if (data.next != null && data.emptyPages >= 3)
                item { Primary("Continue loading") { data.emptyPages = 0 } }
            if (data.loading)
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Red)
                    }
                }
            if (data.error.isNotBlank())
                item {
                    Label(data.error, 15, Tint, mod = Modifier.padding(vertical = 14.dp))
                    Pill("Try again", image = icons.Refresh) { data.advance() }
                }
        }
    }
}

@Composable
private fun CommunitySearch(data: MemberLoad) {
    var query by remember { mutableStateOf("") }
    var order by remember { mutableStateOf("All") }
    Column {
        MemberField("Member name", query) { query = it }
        Strip {
            Pill("Search", order == "Search", icons.Search) {
                if (query.trim().length >= 2) {
                    order = "Search"
                    data.refresh(
                        site("members/")
                            .toHttpUrl()
                            .newBuilder()
                            .addQueryParameter("q", query.trim())
                            .build()
                            .toString()
                    )
                } else
                    data.v
                        .getApplication<android.app.Application>()
                        .note("Enter at least two characters")
            }
            for ((title, sort) in
                listOf(
                    "All" to "",
                    "Most followed" to "&sort=subscribers",
                    "Newest" to "&sort=newest",
                )) {
                Pill(title, order == title) {
                    order = title
                    query = ""
                    data.refresh(site("members/?view=all" + sort))
                }
            }
        }
        Entry("Tagging leaderboard", icons.Leaderboard) { data.v.go("Tagging leaderboard") }
        Section("Members", "Top contributors") { data.v.go("Top contributors") }
    }
}
