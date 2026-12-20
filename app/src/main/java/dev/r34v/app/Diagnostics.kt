package dev.r34v.app

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal enum class Event {
    FEED,
    ARTWORK,
    ACCESS,
    ACCOUNT,
    PLAYER,
    TRANSFER,
    NETWORK,
    LOOKUP,
    UPDATE,
    COMMUNITY,
}

internal object Diagnostics {
    private const val api = "https://api.github.com/repos/joy-arz/R34V-diagnostics"
    private val client =
        OkHttpClient.Builder()
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(22, TimeUnit.SECONDS)
            .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var session: Job? = null
    private val flush = Channel<Unit>(Channel.CONFLATED)

    fun sendNow() {
        if (collecting()) flush.trySend(Unit)
    }

    private val queue = ArrayDeque<String>()
    @Volatile private var accepting = false
    @Volatile var paused = false
    var running by mutableStateOf(false)
        private set

    var status by mutableStateOf("Off")
        private set

    fun collecting() = accepting && !paused

    @Synchronized
    internal fun recordNetwork(line: String) {
        if (!collecting()) return
        if (queue.size >= 64) queue.removeFirst()
        queue.addLast(line)
    }

    @Synchronized
    fun record(event: Event, error: Throwable? = null, http: Int? = null) {
        if (!accepting || paused) return
        if (queue.size >= 64) queue.removeFirst()
        val result =
            when {
                error != null -> failureCode(error)
                http != null && http in 100..599 -> "HTTP " + http
                else -> "ok"
            }
        queue.addLast(event.name + " " + result)
    }

    @Synchronized private fun drain() = queue.toList().also { queue.clear() }

    @Synchronized fun preview() = queue.toList().takeLast(8)

    fun stop() {
        accepting = false
        running = false
        session?.cancel()
        session = null
        scope.launch(Dispatchers.IO) { client.dispatcher.cancelAll() }
        drain()
        status = "Off"
    }

    private fun github(
        token: String,
        suffix: String = "",
        payload: JSONObject? = null,
    ): JSONObject {
        val req =
            Request.Builder()
                .url(api + suffix)
                .header("Authorization", "Bearer $token")
                .header("User-Agent", AGENT)
        if (payload != null)
            req.post(payload.toString().toRequestBody("application/json".toMediaType()))
        client.newCall(req.build()).execute().use { r ->
            if (!r.isSuccessful)
                throw SiteError(
                    "Private repository returned HTTP " +
                        r.code +
                        ". Check repository access and Issues permission."
                )
            return JSONObject(r.body.string())
        }
    }

    fun start(token: String) {
        if (running) return
        flush.tryReceive()
        running = true
        status = "Checking private repository…"
        session =
            scope.launch {
                try {
                    withTimeoutOrNull(30 * 60 * 1000L) {
                        var number = 0
                        while (isActive) {
                            if (!paused && (number == 0 || preview().isNotEmpty())) {
                                val repo =
                                    try {
                                        withContext(Dispatchers.IO) { github(token) }
                                    } catch (e: SiteError) {
                                        throw e
                                    } catch (e: IOException) {
                                        status = "GitHub unavailable · Retrying in 30 seconds"
                                        delay(30_000)
                                        continue
                                    }
                                if (
                                    !repo.optBoolean("private") ||
                                        repo.optString("full_name") != "joy-arz/R34V-diagnostics"
                                )
                                    throw SiteError("Stopped. A private repository is required.")
                                accepting = true

                                val items = drain()
                                if ((number == 0 || items.isNotEmpty()) && !paused) {
                                    val body =
                                        JSONObject()
                                            .put(
                                                "body",
                                                "Android " +
                                                    Build.VERSION.SDK_INT +
                                                    " · R34V " +
                                                    BuildConfig.VERSION_NAME +
                                                    "\n\n" +
                                                    items.joinToString("\n") { "- " + it },
                                            )
                                    if (number == 0)
                                        body.put("title", "Temporary Android connection report")
                                    val result =
                                        withContext(Dispatchers.IO) {
                                            github(
                                                token,
                                                if (number == 0) "/issues"
                                                else "/issues/$number/comments",
                                                body,
                                            )
                                        }
                                    if (number == 0) number = result.getInt("number")
                                    status = "Connected · Private issue #$number"
                                }
                            }
                            withTimeoutOrNull(60_000L) { flush.receive() }
                        }
                    }
                    status = "Session expired"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status =
                        if (e is SiteError) e.message.orEmpty()
                        else "Couldn’t send diagnostics to GitHub."
                } finally {
                    if (session == coroutineContext[Job] || session == null) {
                        session = null
                        accepting = false
                        running = false
                        drain()
                    }
                }
            }
    }
}

@Composable
internal fun DiagnosticPanel() {
    val v = LocalLibrary.current
    var token by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf("") }
    val running = Diagnostics.running
    LaunchedEffect(running) {
        while (running && isActive) {
            preview = Diagnostics.preview().joinToString("\n")
            delay(1500)
        }
    }
    MemberColumn {
        Section("Temporary diagnostics")
        Label(
            "For the repository owner. Send app and Android versions, network type, DNS mode, connection stages, timing, protocols, HTTP codes and error types to private GitHub issues in joy-arz/R34V-diagnostics. Reports remain there until deleted.",
            15,
            Muted,
        )
        Label(
            "No IP addresses, titles, URLs, credentials or message contents are included. Sending pauses in private mode and ends after 30 minutes or on process exit.",
            14,
            Muted,
        )
        Label(Diagnostics.status, 16, bold = true)
        if (running) {
            if (preview.isNotEmpty() && !v.privateSession)
                Pill("Send now") { Diagnostics.sendNow() }
            Primary("Disconnect and clear queue") { Diagnostics.stop() }
            if (preview.isNotEmpty()) {
                Section("Waiting to send")
                Label(preview, 14, Muted)
            }
        } else {
            Label(
                "Use a short-lived fine-grained token limited to this private repository with Issues read and write. The token stays in memory.",
                14,
                Muted,
            )
            MemberField("GitHub token", token, secret = true) { token = it.trim() }
            val valid =
                token.startsWith("github_" + "pat_") && token.length > 30 && !v.privateSession
            Button(
                onClick = {
                    Diagnostics.start(token)
                    token = ""
                },
                enabled = valid,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Connect for 30 minutes")
            }
            if (v.privateSession) Label("Leave private mode to connect.", 14, Tint)
        }
        Entry("Connection test", icons.Wifi) { v.go("Connection") }
    }
}
