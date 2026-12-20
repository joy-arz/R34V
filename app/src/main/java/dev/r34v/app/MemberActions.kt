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
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@Composable
internal fun NewPlaylist(data: MemberLoad) {
    var title by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    Column {
        if (!creating) Entry("New private playlist", icons.Add) { creating = true }
        else {
            MemberField("Playlist title", title) { title = it.take(150) }
            Strip {
                Pill("Create private playlist", title.isNotBlank()) {
                    val name = title.trim()
                    if (name.isNotEmpty())
                        data.send("Playlist created") {
                            mutate(
                                site("create-playlist/"),
                                "add_new_complete",
                                mapOf("title" to name, "description" to "", "is_private" to "1"),
                            )
                            creating = false
                            title = ""
                        }
                }
                Pill("Cancel") { creating = false }
            }
        }
    }
}

private fun Element.visibleControl(selector: String) =
    select(selector).any {
        it.closest(".hidden,[hidden],[style*=display:none],[style*=display: none]") == null
    }

@Composable
internal fun AccountSaves(data: MemberLoad, doc: Document) {
    val url = data.page.key
    val client = data.client
    var lists by remember(doc) { mutableStateOf<List<Destination>?>(null) }
    var error by remember(doc) { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(doc, retry) {
        error = ""
        try {
            lists = client.playlists()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignedOut) {
            data.v.clearSession()
        } catch (e: Exception) {
            error = sourceMessage(e)
        }
    }
    fun change(type: String, saved: Boolean, id: String? = null) {
        data.send(if (saved) "Removed" else "Saved to your account") {
            mutate(
                url,
                if (saved) "delete_from_favourites" else "add_to_favourites",
                favoriteFields(url, type, id),
            )
        }
    }
    Column {
        Label(doc.caption(".vp-title,h1"), 18, bold = true, lines = 3)
        Section("Rule34Video")
        for ((type, title) in listOf("0" to "Favorites", "1" to "Watch later")) {
            val saved = doc.visibleControl("#delete_fav_$type")
            Entry(
                if (saved) "Remove from $title" else "Add to $title",
                if (saved) icons.Check
                else if (type == "0") icons.FavoriteBorder else icons.Schedule,
            ) {
                change(type, saved)
            }
        }
        Section("My playlists", "Manage") { data.v.go("My playlists") }
        NewPlaylist(data)
        if (error.isNotBlank()) {
            Label(error, 15, Tint)
            Pill("Retry") { retry++ }
        } else if (lists == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        lists?.forEach { list ->
            val id = list.url.trimEnd('/').substringAfterLast('/')
            val saved = doc.visibleControl("#delete_playlist_$id")
            Entry(
                list.title,
                if (saved) icons.Check else icons.Add,
                if (saved) "Remove from this playlist" else "Add to this playlist",
            ) {
                change("10", saved, id)
            }
        }
    }
}

@Composable
internal fun Profile(data: MemberLoad, doc: Document) {
    val v = data.v
    val own = data.page.screen == "My profile"
    val path = doc.location().trimEnd('/') + "/"
    val id = path.trimEnd('/').substringAfterLast('/')
    Column {
        Label(
            doc.caption(".ma-hero__id h1,h1").ifBlank { if (own) "My profile" else "Member" },
            24,
            bold = true,
        )
        Label(
            doc.select(".ma-stat").joinToString("  ·  ") { it.text() },
            14,
            Muted,
            mod = Modifier.padding(vertical = 8.dp),
        )
        val info = doc.caption(".ma-about")
        if (info.isNotBlank()) Label(info, 15, mod = Modifier.padding(vertical = 8.dp))
        if (own) Entry("Edit profile", icons.Edit) { v.go("Edit profile") }
        else
            Strip {
                val followed =
                    doc.visibleControl(
                        "[data-unsubscribe-to=user][data-id=$id],.ma-hero .is-subscribed"
                    )
                Pill(if (followed) "Unsubscribe" else "Subscribe", !followed) {
                    val operation = if (followed) "unsubscribe" else "subscribe"
                    data.send(if (followed) "Unsubscribed" else "Subscribed") {
                        mutate(path, operation, mapOf(operation + "_user_id" to id))
                    }
                }
                Pill("Message", image = icons.MailOutline) {
                    v.go("Conversation", site("my/messages/$id/"))
                }
            }
        if (own) {
            Entry("My uploads", icons.VideoLibrary) { v.go("My uploads") }
            Entry("Favorites", icons.FavoriteBorder) { v.go("Favorites") }
            Entry("My playlists", icons.LibraryMusic) { v.go("My playlists") }
        } else {
            for ((route, suffix) in
                listOf(
                    "Member videos" to "videos/",
                    "Member favorites" to "favourites/videos/",
                    "Member playlists" to "playlists/",
                )) {
                val url =
                    doc.select(".ma-ptabs a")
                        .map { it.absUrl("href") }
                        .firstOrNull { routeOf(it)?.screen == route }
                if (url != null)
                    Entry(
                        route.removePrefix("Member ").replaceFirstChar { it.uppercase() },
                        when (route) {
                            "Member videos" -> icons.VideoLibrary
                            "Member favorites" -> icons.FavoriteBorder
                            else -> icons.LibraryMusic
                        },
                    ) {
                        v.go(route, path + suffix)
                    }
            }
        }
    }
}

@Composable
internal fun ProfileEditor(data: MemberLoad, doc: Document) {
    val accountForm = doc.selectFirst("form[data-rdm-account]:has([name=display_name])")
    val form =
        accountForm
            ?: doc.actionForm("change_complete", "edit_profile", "change_profile", "update_profile")
    val fields =
        if (accountForm != null) listOf("display_name")
        else listOf("display_name", "about_me", "about", "city", "website", "interests")
    val inputs =
        fields.mapNotNull { name ->
            form?.selectFirst("input[name=$name]:not([type=hidden]),textarea[name=$name]")?.let {
                name to it
            }
        }
    if (form == null || inputs.isEmpty()) {
        Label("No supported profile fields are available.", 15, Muted)
        return
    }
    val values =
        remember(form) {
            mutableStateMapOf<String, String>().apply {
                for ((name, el) in inputs) put(
                    name,
                    if (el.tagName() == "textarea") el.wholeText() else el.attr("value"),
                )
            }
        }
    Column {
        for ((name, el) in inputs) MemberField(
            name.replace('_', ' ').replaceFirstChar { it.uppercase() },
            values.getValue(name),
            multi = el.tagName() == "textarea",
        ) {
            values[name] = it
        }
        Primary("Save profile") {
            data.send("Profile updated", back = true) {
                if (accountForm != null) {
                    val base =
                        accountForm.select("[data-rdm-base] input[name]").associate {
                            it.attr("name") to it.attr("value")
                        }
                    mutate(site("edit-profile/"), "change_profile", base + values)
                } else submit(form, values.toMap())
            }
        }
    }
}

@Composable
internal fun MessageComposer(data: MemberLoad, doc: Document) {
    val form = doc.actionForm("send", "send_message", "send_message_complete")
    val text = form?.selectFirst("textarea[name=message],textarea[name=text]")
    if (form == null || text == null) {
        Label("Messaging is unavailable for this conversation.", 15, Muted)
        return
    }
    var draft by remember { mutableStateOf("") }
    Column {
        MemberField("Message", draft, multi = true) { draft = it }
        Primary("Send message", draft.isNotBlank()) {
            val body = draft.trim()
            if (body.isNotEmpty())
                data.send("Message sent") {
                    submit(form, mapOf(text.attr("name") to body))
                    draft = ""
                }
        }
    }
}

@Composable
internal fun CommentHeader(data: MemberLoad, doc: Document) {
    val v = data.v
    val url = data.page.key
    val id = siteId(url)?.removePrefix("r34v-") ?: return
    val form = doc.actionForm("add_comment")
    val field = form?.selectFirst("textarea[name=comment],textarea[name=message]")
    var draft by remember { mutableStateOf("") }
    Column {
        Label(doc.caption(".vp-title,h1"), 18, bold = true, lines = 3)
        Strip {
            for (btn in doc.select(".vp-rating a[data-vote]")) {
                val vote = btn.attr("data-vote").toIntOrNull() ?: continue
                val positive = btn.hasClass("rate-like")
                Pill(
                    if (positive) "Like" else "Dislike",
                    btn.hasClass("voted"),
                    if (positive) icons.ThumbUp else icons.ThumbDown,
                ) {
                    data.send("Rating recorded") {
                        mutate(url, "rate", mapOf("video_id" to id, "vote" to vote.toString()))
                    }
                }
            }
            if (doc.actionForm("flag") != null)
                Pill("Report", image = icons.Flag) { v.go("Report video", url) }
        }
        if (!v.signedIn) Entry("Sign in to comment", icons.Person) { v.go("Sign in") }
        else if (form != null && field != null) {
            MemberField("Public comment", draft, multi = true) { draft = it }
            Primary("Post comment", draft.isNotBlank()) {
                val text = draft.trim()
                if (text.isNotEmpty())
                    data.send("Comment submitted") {
                        submit(form, mapOf("video_id" to id, field.attr("name") to text))
                        draft = ""
                    }
            }
        } else Label("Posting is unavailable for this video.", 15, Muted)
        Section("Discussion", "Refresh") { data.refresh() }
    }
}

@Composable
internal fun CommentItem(data: MemberLoad, c: Comment, doc: Document) {
    Column(Modifier.padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(
                c.name,
                16,
                if (c.author.isBlank()) Paper else Tint,
                true,
                Modifier.weight(1f).clickable(enabled = c.author.isNotBlank()) {
                    data.v.go("Member", c.author)
                },
                lines = 2,
            )
            Label(c.date, 13, Muted)
        }
        Label(c.text, 15, mod = Modifier.padding(vertical = 6.dp))
        if (data.v.signedIn) {
            val el = doc.selectFirst("[data-comment-id=" + c.id + "]")
            val editForm = doc.actionForm("edit_comment")
            val input = editForm?.selectFirst("textarea[name=comment],textarea[name=entry]")
            if (el?.selectFirst(".comment-edit") != null && editForm != null && input != null) {
                var editing by remember { mutableStateOf(false) }
                var text by remember {
                    mutableStateOf(el.caption(".original-text").ifBlank { c.text })
                }
                if (editing) {
                    MemberField("Edit comment", text, multi = true) { text = it }
                    Strip {
                        Pill("Save changes", text.isNotBlank()) {
                            if (text.isNotBlank())
                                data.send("Comment updated") {
                                    submit(
                                        editForm,
                                        mapOf(
                                            "comment_id" to c.id,
                                            input.attr("name") to text.trim(),
                                        ),
                                    )
                                    editing = false
                                }
                        }
                        Pill("Cancel") { editing = false }
                    }
                } else Pill("Edit", image = icons.Edit) { editing = true }
            }
            Row {
                for ((selector, vote) in
                    listOf(".comment-like" to "1", ".comment-dislike" to "-1")) {
                    if (el?.selectFirst(selector) != null)
                        Tool(
                            if (vote == "1") icons.ThumbUp else icons.ThumbDown,
                            if (vote == "1") "Upvote" else "Downvote",
                        ) {
                            data.send("Vote recorded") {
                                mutate(
                                    data.page.key,
                                    "vote_comment",
                                    mapOf("comment_id" to c.id, "vote" to vote),
                                )
                            }
                        }
                }
            }
        }
        HorizontalDivider(color = Panel)
    }
}

@Composable
internal fun Report(data: MemberLoad, doc: Document) {
    val form = doc.actionForm("flag")
    if (form == null) {
        Label("Reporting is currently unavailable.", 15, Muted)
        return
    }
    var reason by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }
    Column {
        Section("Reason for reporting")
        form.select("input[name=flag_id]").forEach {
            val value = it.attr("value")
            val label = it.closest("label")?.text() ?: it.parent()?.text().orEmpty()
            Entry(
                label,
                if (value == reason) icons.RadioButtonChecked else icons.RadioButtonUnchecked,
            ) {
                reason = value
            }
        }
        MemberField("Details", details, multi = true) { details = it }
        Primary("Submit report", reason.isNotBlank()) {
            if (reason.isNotBlank())
                data.send("Report submitted", back = true) {
                    submit(form, mapOf("flag_id" to reason, "flag_message" to details.trim()))
                }
        }
    }
}

@Composable
internal fun RemoveSave(data: MemberLoad, clip: Clip) {
    val list = data.page.screen
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        Strip {
            Pill("Confirm removal", true) {
                val type =
                    when (list) {
                        "Favorites" -> "0"
                        "Watch later online" -> "1"
                        else -> "10"
                    }
                val id = data.page.key.trimEnd('/').substringAfterLast('/')
                data.send("Removed from list") {
                    mutate(clip.uri, "delete_from_favourites", favoriteFields(clip.uri, type, id))
                }
            }
            Pill("Cancel") { confirming = false }
        }
    } else TextButton(onClick = { confirming = true }) { Label("Remove from list", 14, Tint) }
}
