package dev.r34v.app

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal fun uploadLink(url: String): Boolean {
    val u = url.toHttpUrlOrNull() ?: return false
    return firstParty(u) &&
        u.pathSegments.first() in
            setOf("upload", "upload-video", "add-video", "post-video", "create-video")
}

@Composable
internal fun Publishing(data: MemberLoad, doc: Document) {
    val link = doc.select("a[href]").map { it.absUrl("href") }.firstOrNull(::uploadLink)
    if (link != null) Entry("Upload video", icons.CloudUpload) { data.v.go("Upload video", link) }
    else Label("No upload link is available for this account.", 14, Muted)
    Section("Submission status", "Refresh") { data.refresh() }
}

@Composable
internal fun UploadOptions(data: MemberLoad, doc: Document, id: String) {
    if (id.toLongOrNull() == null) return
    val item = doc.selectFirst("[data-rdm-item][data-id=$id]") ?: return
    val status = item.caption(".ma-v__status,.ma-v__m,.ma-status,.status,[data-rdm-status]")
    if (status.isNotBlank()) Label(status, 14, Muted)
    var deleting by remember(id) { mutableStateOf(false) }
    val edit = item.selectFirst("[data-rdm-edit-link]")?.absUrl("href").orEmpty()
    Strip {
        if (edit.startsWith(site("edit-video/$id/")))
            Pill("Edit", image = icons.Edit) { data.v.go("Edit upload", edit) }
        else if (uploadLink(edit)) Pill("Continue upload") { data.v.go("Upload video", edit) }
        if (
            !item.hasAttr("data-rdm-locked") &&
                item.select("input[name]").any {
                    it.attr("name") == "delete[]" &&
                        it.attr("value") == id &&
                        !it.hasAttr("disabled")
                }
        )
            Pill("Delete", image = icons.DeleteOutline) { deleting = true }
    }
    if (deleting) {
        Label("Permanently delete this upload from Rule34Video?", 15)
        Strip {
            Pill("Delete upload", true) {
                data.send("Upload deleted") {
                    mutate(site("my/videos/"), "delete_from_uploaded", mapOf("delete[]" to id))
                }
            }
            Pill("Cancel") { deleting = false }
        }
    }
}

internal fun editableFields(form: Element) =
    form.select("input[name],textarea[name],select[name]").filter {
        it.attr("type") !in setOf("file", "submit", "button", "hidden", "password", "reset") &&
            !it.hasAttr("disabled") &&
            it.attr("name") in
                setOf(
                    "title",
                    "description",
                    "tags",
                    "is_private",
                    "category_id",
                    "language_id",
                    "allow_comments",
                    "allow_rating",
                    "model",
                    "models",
                    "rules",
                    "agree",
                    "accept_rules",
                    "terms",
                    "copyright",
                    "about_me",
                    "about",
                    "city",
                    "country_id",
                    "website",
                    "interests",
                    "gender",
                    "occupation",
                    "relationship_status",
                )
    }

@Composable
private fun DetailFields(form: Element, values: MutableMap<String, String>) {
    for (el in editableFields(form).distinctBy { it.attr("name") }) {
        val name = el.attr("name")
        val label =
            el.closest("label")?.text()?.takeIf { it.length in 1..90 }
                ?: name.replace('_', ' ').replaceFirstChar { it.uppercase() }
        val type = el.attr("type")
        when {
            type == "checkbox" -> {
                val yes = el.attr("value").ifEmpty { "1" }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(
                        values[name] == yes,
                        { if (it) values[name] = yes else values.remove(name) },
                    )
                    Label(label, 14)
                }
            }
            type == "radio" || el.tagName() == "select" -> {
                val options =
                    if (type == "radio")
                        form.select("input[type=radio]").filter { it.attr("name") == name }
                    else el.select("option")
                Label(name.replace('_', ' '), 14, Muted)
                Strip {
                    options.forEach { o ->
                        Pill(
                            o.closest("label")?.text()?.takeIf { type == "radio" }
                                ?: o.text().ifBlank { o.attr("value") },
                            values[name] == o.attr("value"),
                        ) {
                            values[name] = o.attr("value")
                        }
                    }
                }
            }
            else ->
                MemberField(label, values[name].orEmpty(), multi = el.tagName() == "textarea") {
                    values[name] = it
                }
        }
    }
}

internal fun fieldDefaults(form: Element) =
    editableFields(form)
        .filter { it.attr("type") !in listOf("radio", "checkbox") || it.hasAttr("checked") }
        .associate {
            it.attr("name") to
                when (it.tagName()) {
                    "textarea" -> it.wholeText()
                    "select" ->
                        it.selectFirst("option[selected],option:only-child")
                            ?.attr("value")
                            .orEmpty()
                    else -> it.attr("value")
                }
        }

@Composable
internal fun UploadForm(data: MemberLoad, doc: Document) {
    val ctx = LocalContext.current
    val file = doc.selectFirst("form[data-rdm-upload-file]") ?: doc.actionForm("upload_file")
    val form =
        doc.selectFirst("form[data-rdm-upload-details]")
            ?: doc.actionForm("add_new_complete", "edit_complete")
    val fresh = data.page.screen == "Upload video"
    var hash by remember(doc) { mutableStateOf(form?.field("file_hash").orEmpty()) }
    if (
        form == null ||
            form.field("action") !in
                setOf("add_new_complete", "edit_complete", "edit_video", "change_complete") ||
            fresh && file == null && hash.isEmpty()
    ) {
        Label("The site hasn’t provided a supported video form.", 15, Muted)
        return
    }
    val values =
        remember(doc) { mutableStateMapOf<String, String>().apply { putAll(fieldDefaults(form)) } }
    var selected by remember(doc) { mutableStateOf<Uri?>(null) }
    var progress by remember(doc) { mutableFloatStateOf(0f) }
    var consent by remember(doc) { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            (ctx as? MainActivity)?.picking = false
            if (uri?.scheme == "content") {
                selected = uri
                progress = 0f
            }
        }
    Column {
        if (fresh && hash.isEmpty())
            Entry(
                if (selected == null) "Choose video" else "Video selected",
                icons.VideoFile,
                "Select a local video. Keep this screen open during transfer.",
            ) {
                if (!data.sending) {
                    (ctx as? MainActivity)?.picking = true
                    picker.launch("video/*")
                }
            }
        if (data.sending && fresh) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                color = Red,
            )
            Label("Uploading · " + (progress * 100).toInt() + "%", 14, Muted)
        }
        DetailFields(form, values)
        val rules = doc.caption("[data-rdm-rules],.upload-rules")
        if (rules.isNotBlank()) Label(rules, 14, Muted)
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Checkbox(consent, { consent = it })
            Label("I have permission to publish this video and agree to the site rules.", 14)
        }
        val ready =
            consent &&
                !data.sending &&
                (!fresh || selected != null || hash.isNotBlank()) &&
                values["title"]?.isNotBlank() == true
        Button(
            enabled = ready,
            onClick = {
                val fields = values.toMutableMap()
                val uri = selected
                data.send(if (fresh) "Video submitted" else "Video saved", true) {
                    if (fresh) {
                        if (hash.isBlank() && uri != null && file != null) {
                            hash =
                                withContext(Dispatchers.IO) {
                                    val resolver = ctx.contentResolver
                                    if (resolver.getType(uri)?.startsWith("video/") != true)
                                        throw SiteError("Choose a video file.")
                                    val length =
                                        resolver
                                            .query(
                                                uri,
                                                arrayOf(OpenableColumns.SIZE),
                                                null,
                                                null,
                                                null,
                                            )
                                            ?.use { if (it.moveToFirst()) it.getLong(0) else 0L }
                                            ?: 0L
                                    resolver.openInputStream(uri)?.use { input ->
                                        upload(file, input, length) {
                                            withContext(Dispatchers.Main) { progress = it }
                                        }
                                    } ?: throw SiteError("Can’t open the selected video.")
                                }
                        }
                        if (hash.isBlank()) unsupported()
                        fields["file_hash"] = hash
                        fields["file"] = hash + ".mp4"
                    }
                    submit(form, fields)
                }
            },
        ) {
            Text(if (fresh) "Submit video" else "Save changes")
        }
    }
}

@Composable
internal fun AccountChanges(data: MemberLoad, doc: Document) {
    val account = doc.selectFirst("form[data-rdm-account]")
    for (form in doc.select("form[data-rdm-profile-form]")) {
        if (
            editableFields(form).isEmpty() ||
                form.field("action") !in
                    setOf("change_profile", "edit_profile", "update_profile", "change_complete")
        )
            continue
        val values =
            remember(form) {
                mutableStateMapOf<String, String>().apply { putAll(fieldDefaults(form)) }
            }
        DetailFields(form, values)
        Pill("Save details") { data.send("Details saved") { submit(form, values.toMap()) } }
    }
    val delete = doc.selectFirst("#rdm-delete-dialog form,form#rdm-delete-dialog")
    val canDelete =
        delete?.field("action") in
            setOf("delete_account", "delete_profile", "delete_member", "delete_complete")
    if (account == null && !canDelete) return
    var mode by remember { mutableStateOf("") }
    Section("Account security")
    Strip {
        if (account != null) {
            Pill("Change email", mode == "email") { mode = "email" }
            Pill("Change password", mode == "password") { mode = "password" }
        }
        if (canDelete) Pill("Delete account") { mode = "delete" }
    }
    if (mode.isBlank()) return
    key(mode) {
        var current by remember { mutableStateOf("") }
        var value by remember { mutableStateOf("") }
        var repeat by remember { mutableStateOf("") }
        MemberField("Current password", current, secret = true) { current = it }
        when (mode) {
            "password" -> {
                MemberField("New password", value, secret = true) { value = it }
                MemberField("Repeat new password", repeat, secret = true) { repeat = it }
            }
            "email" -> MemberField("New email", value) { value = it.trim() }
            else -> {
                Label("Account deletion is permanent. Type DELETE to confirm.", 15, Tint)
                MemberField("Confirmation", value) { value = it }
            }
        }
        val valid =
            current.isNotEmpty() &&
                when (mode) {
                    "password" -> value.isNotEmpty() && value == repeat
                    "email" -> value.contains('@')
                    else -> value == "DELETE" && canDelete
                }
        Button(
            enabled = valid && !data.sending,
            onClick = {
                val action = mode
                data.send(
                    when (action) {
                        "email" -> "Check your new email for confirmation."
                        "password" -> "Password changed"
                        else -> "Deletion request confirmed"
                    }
                ) {
                    when (action) {
                        "email" ->
                            mutate(
                                site("change-email/"),
                                "change_email",
                                mapOf(
                                    "old_pass" to current,
                                    "email" to value,
                                    "email_link" to "/email/",
                                ),
                            )
                        "password" ->
                            mutate(
                                site("change-password/"),
                                "change_pass",
                                mapOf("old_pass" to current, "pass" to value, "pass2" to repeat),
                            )
                        "delete" -> {
                            val form = delete ?: unsupported()
                            val name =
                                form.selectFirst("input[type=password][name]")?.attr("name")
                                    ?: unsupported()
                            submit(form, mapOf(name to current))
                            data.v.clearSession()
                        }
                    }
                    mode = ""
                }
            },
        ) {
            Text(if (mode == "delete") "Permanently delete account" else "Save changes")
        }
        TextButton(onClick = { mode = "" }) { Text("Cancel") }
    }
}
