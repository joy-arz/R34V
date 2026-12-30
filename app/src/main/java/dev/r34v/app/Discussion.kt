package dev.r34v.app

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal fun orderedComments(comments: List<Comment>, order: String): List<Comment> {
    val rows = comments.distinctBy { it.id }
    if (order == "Newest") return rows.sortedByDescending { it.id.toLongOrNull() }
    if (order == "Oldest") return rows.sortedBy { it.id.toLongOrNull() }
    val ids = rows.map { it.id }.toSet()
    val byParent = rows.groupBy { it.parent }
    val output = mutableListOf<Comment>()
    val seen = mutableSetOf<String>()
    fun append(root: Comment) {
        val queue = ArrayDeque<Comment>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val c = queue.removeLast()
            if (!seen.add(c.id)) continue
            output.add(c)
            byParent[c.id]?.asReversed()?.forEach(queue::add)
        }
    }
    rows.filter { it.parent !in ids }.forEach(::append)
    rows.filterNot { it.id in seen }.forEach(::append)
    return output
}

internal fun Document.commentForm(id: String, action: String): Element? {
    if (id.toLongOrNull() == null) return null
    val el = selectFirst(".list-comments [data-comment-id=$id]") ?: return null
    return select("form").firstOrNull { form ->
        form.field("action") == action &&
            (form.field("comment_id") == id ||
                (form.field("comment_id").isEmpty() &&
                    (form.closest("[data-comment-id]") == el ||
                        el.selectFirst(
                            if (action == "delete_comment")
                                ".comment-delete,[data-action=delete_comment]"
                            else ".comment-report,[data-action=report_comment]"
                        ) != null)))
    }
}

@Composable
internal fun CommentOptions(data: MemberLoad, c: Comment, doc: Document) {
    val v = data.v
    val canWrite = v.signedIn && !v.privateSession
    val deletion = if (canWrite) doc.commentForm(c.id, "delete_comment") else null
    val report = if (canWrite) doc.commentForm(c.id, "report_comment") else null
    var choice by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    Box {
        Tool(icons.MoreVert, "Comment options") { choice = "menu" }
        DropdownMenu(expanded = choice == "menu", onDismissRequest = { choice = "" }) {
            DropdownMenuItem(
                text = { Text("Hide on device") },
                onClick = {
                    choice = ""
                    v.toggle("Hidden comments", c.id)
                },
            )
            if (deletion != null)
                DropdownMenuItem(text = { Text("Delete comment") }, onClick = { choice = "delete" })
            if (report != null)
                DropdownMenuItem(text = { Text("Report comment") }, onClick = { choice = "report" })
        }
    }
    if (choice == "delete" || choice == "report") {
        val remove = choice == "delete"
        val form = (if (remove) deletion else report) ?: return
        val input = form.selectFirst("textarea[name]")?.attr("name")
        AlertDialog(
            onDismissRequest = { choice = "" },
            title = { Text(if (remove) "Delete your comment?" else "Report this comment?") },
            text = {
                if (!remove && input != null)
                    MemberField("Reason", reason, multi = true) { reason = it }
                else
                    Text(
                        if (remove) "This permanently removes the comment from the website."
                        else "Send this comment to the website for review."
                    )
            },
            confirmButton = {
                TextButton(
                    enabled = remove || input == null || reason.isNotBlank(),
                    onClick = {
                        choice = ""
                        data.send(if (remove) "Comment deleted" else "Report submitted") {
                            val fields = mutableMapOf("comment_id" to c.id)
                            if (!remove && input != null) fields[input] = reason
                            submit(form, fields)
                        }
                    },
                ) {
                    Text(if (remove) "Delete" else "Report")
                }
            },
            dismissButton = { TextButton(onClick = { choice = "" }) { Text("Cancel") } },
        )
    }
}
