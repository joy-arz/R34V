package dev.r34v.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Element

data class Credit(val name: String, val url: String)

data class VideoCredits(val artists: List<Credit> = emptyList(), val uploader: Credit? = null) {
    val names
        get() = artists.map { it.name } + listOfNotNull(uploader?.name)

    val artistLabel
        get() = if (artists.size > 1) "Artists" else "Artist"

    val artistNames
        get() = artists.joinToString(", ") { it.name }

    fun json(): JSONObject {
        fun entry(c: Credit) = JSONObject().put("name", c.name).put("url", c.url)
        return JSONObject()
            .put("artists", JSONArray(artists.map(::entry)))
            .put("uploader", uploader?.let(::entry))
    }
}

private fun credit(name: String, url: String, artist: Boolean): Credit? {
    if (!livePage(url) || name.isBlank() || name.length > 120) return null
    val path = URI(url).rawPath
    if (!(if (artist) Regex("/models/[^/]+/?") else Regex("/members/[0-9]+/?")).matches(path))
        return null
    if (URI(url).path.split('/').any { it == "." || it == ".." }) return null
    return Credit(name.trim(), site(path.trim('/') + "/"))
}

internal fun readCredits(obj: JSONObject?): VideoCredits? {
    if (obj == null) return null
    fun read(row: JSONObject, artist: Boolean) =
        credit(row.optString("name"), row.optString("url"), artist)
    val artists = obj.optJSONArray("artists") ?: JSONArray()
    return VideoCredits(
        (0 until artists.length()).mapNotNull { i ->
            artists.optJSONObject(i)?.let { read(it, true) }
        },
        obj.optJSONObject("uploader")?.let { read(it, false) },
    )
}

// Restrict lookups to the current video's credit groups. Sidebars and comments
// also contain profile links, including unrelated artists and members.
internal fun parseCredits(root: Element, card: Boolean = false): VideoCredits? {
    fun link(a: Element, artist: Boolean): Credit? {
        val name = a.selectFirst(".name")?.text()?.takeIf { it.isNotBlank() } ?: a.text()
        return credit(name, a.absUrl("href"), artist)
    }
    val artists =
        root
            .select(
                if (card) "a[href*=/models/]"
                else
                    ".vp-tags a.video_meta_pill[href*=/models/], .vp-credits a[href*=/models/], .video-info .artists a[href*=/models/]"
            )
            .mapNotNull { link(it, true) }
            .distinctBy { it.url }
    val uploader =
        root
            .select(
                if (card) "a[href*=/members/]"
                else ".vp-credits a[href*=/members/], .video-info .uploader a[href*=/members/]"
            )
            .firstNotNullOfOrNull { link(it, false) }
    if (
        artists.isEmpty() &&
            uploader == null &&
            (card || root.selectFirst(".vp-credits,.vp-tags") == null)
    )
        return null
    return VideoCredits(artists, uploader)
}

internal fun Clip.credited(value: VideoCredits?) =
    if (value == null || !watchPage(uri)) this
    else copy(credits = value, author = value.artistNames)

@Composable
internal fun LoadCredits(c: Clip) {
    val v = LocalLibrary.current
    if (!watchPage(c.uri) || c.credits != null || v.restoring) return
    LaunchedEffect(c.uri, v.privateSession, v.member) {
        delay(400)
        try {
            v.loadCredits(c)
        } catch (e: CancellationException) {
            throw e
        } catch (_: java.io.IOException) {
            /* Playback also reads the full credit section. */
        }
    }
}

@Composable
internal fun CreditRows(c: Clip) {
    val v = LocalLibrary.current
    val credits = v.withCredits(c).credits
    if (credits == null) {
        Label("Credits unavailable", 14, Muted, mod = Modifier.padding(vertical = 10.dp))
        return
    }
    @Composable
    fun row(person: Credit, artist: Boolean) {
        val followed = person.name in v.ids("Following")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                Modifier.weight(1f)
                    .clickable {
                        v.showPlayer = false
                        v.go(if (artist) "Artist" else "Member", person.url)
                    }
                    .heightIn(min = 48.dp)
                    .padding(vertical = 6.dp)
            ) {
                Label(if (artist) "Artist" else "Uploader", 13, Muted)
                Label(person.name, 16, Tint, true)
            }
            Pill(if (followed) "Following" else "Follow", !followed) {
                v.toggle("Following", person.name)
            }
        }
    }
    if (credits.artists.isEmpty())
        Label("Artist not listed", 14, Muted, mod = Modifier.padding(vertical = 8.dp))
    credits.artists.forEach { row(it, true) }
    if (credits.uploader == null)
        Label("Uploader not listed", 14, Muted, mod = Modifier.padding(vertical = 8.dp))
    else row(credits.uploader, false)
}
