package dev.r34v.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.io.*
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Request
import org.json.JSONObject

enum class Phase {
    Queued,
    Running,
    Paused,
    Failed,
    Ready,
    Waiting,
}

data class Transfer(
    val key: String,
    val quality: Int,
    val work: String,
    val phase: Phase,
    val done: Long = 0,
    val size: Long = 0,
    val validator: String = "",
    val message: String = "",
    val downloadUrl: String = "",
    val folder: String = "",
    val destination: String = "",
    val memberOnly: Boolean = false,
    val owner: String = "",
) {
    fun allowedFor(current: String) = !memberOnly || (owner.isNotEmpty() && owner == current)

    fun encode() =
        JSONObject()
            .put("q", quality)
            .put("w", work)
            .put("p", phase.name)
            .put("d", done)
            .put("s", size)
            .put("v", validator)
            .put("m", message)
            .put("url", downloadUrl)
            .put("folder", folder)
            .put("destination", destination)
            .put("memberOnly", memberOnly)
            .put("owner", owner)
            .toString()

    companion object {
        fun read(key: String, json: String) =
            JSONObject(json).run {
                Transfer(
                    key,
                    getInt("q"),
                    getString("w"),
                    Phase.valueOf(getString("p")),
                    getLong("d"),
                    getLong("s"),
                    getString("v"),
                    getString("m"),
                    optString("url"),
                    optString("folder"),
                    optString("destination"),
                    optBoolean("memberOnly"),
                    optString("owner"),
                )
            }
    }
}

class Downloads private constructor(val app: Context) {
    companion object {
        @Volatile private var instance: Downloads? = null

        fun get(ctx: Context): Downloads =
            instance
                ?: synchronized(this) {
                    instance ?: Downloads(ctx.applicationContext).also { instance = it }
                }
    }

    // A single process owns the files and ledger. Job IDs fence paused or replaced workers.
    private val directory = File(app.filesDir, "downloads").apply { mkdirs() }
    private val store = app.getSharedPreferences("transfers", Context.MODE_PRIVATE)
    private val mutable =
        MutableStateFlow(
            store.all.mapValues { (key, value) -> Transfer.read(key, value as String) }
        )
    val transfers = mutable.asStateFlow()
    internal val locks = ConcurrentHashMap<String, Any>()
    private val manager
        get() = WorkManager.getInstance(app)

    fun file(key: String, partial: Boolean = false) =
        File(directory, key + if (partial) ".part" else ".video")

    fun cover(key: String) = File(directory, key + ".cover")

    @Synchronized
    fun attachCover(key: String, id: String, temp: File) {
        if (mutable.value[key]?.work == id) temp.renameTo(cover(key))
    }

    fun local(key: String): Uri? {
        val x = mutable.value[key]?.takeIf { it.phase == Phase.Ready } ?: return null
        if (x.destination.isNotEmpty()) return Uri.parse(x.destination)
        return file(key).takeIf { it.isFile }?.let(Uri::fromFile)
    }

    private fun put(x: Transfer) {
        store.edit().putString(x.key, x.encode()).apply()
        mutable.value = mutable.value + (x.key to x)
    }

    @Synchronized
    fun start(
        c: Clip,
        quality: Int,
        offered: String = "",
        memberOnly: Boolean = false,
        owner: String = "",
    ) {
        val old = mutable.value[c.id]
        val address = offered.ifEmpty { old?.downloadUrl.orEmpty() }
        if (c.site) require(watchPage(c.uri) && (address.isEmpty() || siteMedia(address)))
        else require(address.isEmpty() && (c.sample || c.remote || c.uri.startsWith("content://")))
        if (old != null && old.phase !in listOf(Phase.Paused, Phase.Failed, Phase.Waiting)) return
        val q = old?.quality ?: if (c.sample) sampleQuality(quality) else if (c.site) quality else 0
        val settings = app.prefs()
        val constraints =
            Constraints.Builder()
                .setRequiredNetworkType(
                    if (c.remote || c.site) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED
                )
                .setRequiresBatteryNotLow(settings.getBoolean("setting:Pause on low battery", true))
                .build()
        val job =
            OneTimeWorkRequestBuilder<TransferWorker>()
                .setInputData(workDataOf("clip" to c.id))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, java.util.concurrent.TimeUnit.SECONDS)
                .addTag("r34v-transfer")
                .build()
        put(
            (old
                    ?: Transfer(
                        c.id,
                        q,
                        "",
                        Phase.Queued,
                        folder = settings.getString("downloadTree", "").orEmpty(),
                        memberOnly = memberOnly,
                        owner = if (memberOnly) owner else "",
                    ))
                .copy(
                    work = job.id.toString(),
                    downloadUrl = address,
                    phase = Phase.Queued,
                    message = "",
                )
        )
        manager.enqueueUniqueWork("copy-" + c.id, ExistingWorkPolicy.REPLACE, job)
    }

    @Synchronized
    fun pauseMembers() {
        mutable.value.values
            .filter {
                it.memberOnly && it.phase in listOf(Phase.Running, Phase.Queued, Phase.Waiting)
            }
            .forEach { pause(it.key) }
    }

    @Synchronized
    fun pause(key: String) {
        val x = mutable.value[key] ?: return
        if (x.phase in listOf(Phase.Queued, Phase.Running, Phase.Waiting)) {
            put(x.copy(work = "", phase = Phase.Paused, message = ""))
            manager.cancelUniqueWork("copy-$key")
        }
    }

    @Synchronized
    fun remove(key: String) {
        if (key !in mutable.value) return
        val target = mutable.value[key]?.destination.orEmpty()
        if (target.isNotEmpty())
            CoroutineScope(Dispatchers.IO).launch {
                val removed =
                    runCatching {
                            DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(target))
                        }
                        .getOrDefault(false)
                if (!removed)
                    withContext(Dispatchers.Main) {
                        app.note("Couldn’t remove the file from your selected folder.")
                    }
            }
        manager.cancelUniqueWork("copy-$key")
        mutable.value = mutable.value - key
        store.edit().remove(key).apply()
        file(key, true).delete()
        file(key).delete()
        cover(key).delete()
    }

    @Synchronized
    fun active(key: String, id: String) =
        mutable.value[key]?.takeIf { it.work == id && it.phase != Phase.Ready }

    @Synchronized
    fun update(x: Transfer) {
        if (active(x.key, x.work) == null) throw CancellationException()
        val quota = quotaBytes(app.prefs().getInt("quota", 10))
        val others =
            mutable.value.values.filter { it.key != x.key }.sumOf { maxOf(it.size, it.done) }
        if (!fitsQuota(others, maxOf(x.size, x.done), quota)) throw Limit("Storage limit reached")
        put(x)
    }

    @Synchronized
    fun stop(key: String, id: String, reason: String, retry: Boolean) {
        val x = active(key, id) ?: return
        put(
            x.copy(
                phase = if (retry) Phase.Waiting else Phase.Failed,
                message = reason,
                done = file(key, true).length(),
            )
        )
    }

    @Synchronized
    fun complete(x: Transfer) {
        if (active(x.key, x.work) == null) throw CancellationException()
        if (x.destination.isEmpty()) {
            if (!file(x.key, true).renameTo(file(x.key))) throw IOException()
        } else file(x.key, true).delete()
        put(
            x.copy(
                phase = Phase.Ready,
                size = x.done,
                message = "",
                downloadUrl = "",
                validator = "",
            )
        )
    }
}

private class Limit(message: String) : IOException(message)

private class LinkExpired : IOException()

private class WaitForWifi : IOException()

private fun Context.wifiAvailable(): Boolean {
    val net = getSystemService(ConnectivityManager::class.java)
    return net.getNetworkCapabilities(net.activeNetwork)
        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
}

class TransferWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    private val key = inputData.getString("clip").orEmpty()
    private val task = id.toString()
    private val db = Downloads.get(ctx)
    private val ctx = applicationContext
    private val part = db.file(key, true)
    private val channel = "offline"

    private fun foreground(): ForegroundInfo {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channel, "Offline transfers", NotificationManager.IMPORTANCE_LOW)
        )
        val n =
            NotificationCompat.Builder(ctx, channel)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("R34V")
                .setContentText("Saving video for offline use")
                .setOngoing(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .build()
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(id.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(id.hashCode(), n)
    }

    override suspend fun doWork(): Result =
        withContext(Dispatchers.IO) {
            try {
                val x = db.active(key, task) ?: return@withContext Result.success()
                if (x.memberOnly) {
                    val vault = EncryptedSession(ctx)
                    if (x.owner.isBlank())
                        throw Limit("Older private download. Remove this transfer and start again.")
                    if (vault.read().isEmpty() || !x.allowedFor(vault.owner))
                        throw Limit("Sign in to the original account to resume.")
                }
                SiteNetwork.init(ctx)
                var source =
                    if (x.downloadUrl.isNotEmpty()) x.downloadUrl
                    else if (key.startsWith("demo") && x.quality != 0) {
                        val art = key.removePrefix("demo").toInt()
                        samples[art].source(x.quality)
                    } else {
                        savedClip()?.optString("url")?.takeIf { it.isNotBlank() }
                            ?: throw Limit("Source removed")
                    }
                checkNetwork(source)
                if (watchPage(source)) source = resolveAgain(x)
                if (key.startsWith("r34v-") && !db.cover(key).exists()) saveCover()
                try {
                    setForeground(foreground())
                } catch (_: IllegalStateException) {
                    /* Use regular job time if background start is denied. */
                }
                fun transfer() {
                    synchronized(db.locks.getOrPut(key) { Any() }) {
                        val active = db.active(key, task) ?: return@synchronized
                        db.update(active.copy(phase = Phase.Running, message = ""))
                        when {
                            source.startsWith("asset:///") -> {
                                val path = source.removePrefix("asset:///")
                                ctx.assets.open(path).use {
                                    copy(it, it.available().toLong(), 0, "", false)
                                }
                            }
                            source.startsWith("content://") -> {
                                val uri = Uri.parse(source)
                                val len =
                                    ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                                        it.length
                                    } ?: -1L
                                ctx.contentResolver.openInputStream(uri)?.use {
                                    copy(it, len, 0, "", false)
                                } ?: throw Limit("File unavailable")
                            }
                            linkType(source) == LinkType.Media ||
                                (active.downloadUrl.isNotEmpty() && siteMedia(source)) ->
                                fetch(source, active)
                            else -> throw Limit("Unsupported source")
                        }
                    }
                }
                try {
                    transfer()
                } catch (_: LinkExpired) {
                    source = resolveAgain(x)
                    try {
                        transfer()
                    } catch (_: LinkExpired) {
                        throw Limit("Link expired. Check your account and retry.")
                    }
                }
                Diagnostics.record(Event.TRANSFER)
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diagnostics.record(Event.TRANSFER, e)
                val retry =
                    e is WaitForWifi ||
                        (e is IOException &&
                            e !is Limit &&
                            e !is SignedOut &&
                            e !is SiteError &&
                            runAttemptCount < 5)
                val message =
                    when (e) {
                        is WaitForWifi -> "Waiting for Wi-Fi"
                        is SignedOut -> "Session expired. Sign in and resume this transfer."
                        is SiteError -> sourceMessage(e)
                        is Limit -> e.message!!
                        is SecurityException -> "Access expired. Select the file again."
                        else ->
                            if (retry) "Retrying transfer"
                            else "Transfer failed. Check source and storage."
                    }
                db.stop(key, task, message, retry)
                if (retry) Result.retry() else Result.failure()
            }
        }

    private fun savedClip(): org.json.JSONObject? {
        val clips =
            try {
                org.json.JSONArray(ctx.prefs().getString("clips", null) ?: return null)
            } catch (_: org.json.JSONException) {
                return null
            }
        return (0 until clips.length()).asSequence().mapNotNull(clips::optJSONObject).firstOrNull {
            it.optString("id") == key
        }
    }

    private fun saveCover() {
        // Optional and bounded. A missing poster must never block the video transfer.
        var temp: File? = null
        try {
            val poster = savedClip()?.optString("poster") ?: return
            if (!trustedPoster(poster)) return
            val call = streamClient.newCall(Request.Builder().url(poster).build())
            call.timeout().timeout(6, java.util.concurrent.TimeUnit.SECONDS)
            call.execute().use { res ->
                if (!res.isSuccessful || res.body.contentType()?.type != "image") return
                val input = res.body.source()
                if (input.request(2 * MiB + 1)) return
                val output = File.createTempFile("cover", ".part", db.cover(key).parentFile)
                temp = output
                output.writeBytes(input.readByteArray())
                db.attachCover(key, task, output)
            }
        } catch (_: IOException) {} finally {
            temp?.delete()
        }
    }

    private fun checkNetwork(source: String) {
        if (
            source.startsWith("https:", true) &&
                ctx.prefs().getBoolean("setting:Wi-Fi only", true) &&
                !ctx.wifiAvailable()
        )
            throw WaitForWifi()
    }

    private suspend fun resolveAgain(x: Transfer): String {
        val saved = org.json.JSONArray(ctx.prefs().getString("clips", "[]")!!)
        val url =
            (0 until saved.length())
                .map(saved::getJSONObject)
                .firstOrNull { it.getString("id") == key }
                ?.getString("url") ?: throw Limit("Source removed")
        if (!watchPage(url)) throw Limit("Missing video page")
        val info =
            if (x.memberOnly) {
                val store = EncryptedSession(ctx)
                val cookies = store.read()
                if (!x.allowedFor(store.owner))
                    throw Limit("Sign in to the original account to refresh.")
                if (db.active(key, task) == null) throw CancellationException()
                val session =
                    MemberClient(
                        store =
                            object : SessionStore {
                                override fun read() = cookies

                                override fun save(cookies: List<okhttp3.Cookie>) {}

                                override fun delete() {}
                            }
                    )
                if (!session.restore()) throw Limit("Sign in again to refresh this download.")
                Rule34Video.parseVideo(url, session.page(url).outerHtml())
            } else Rule34Video.resolve(url)
        val choice =
            if (x.downloadUrl.isEmpty()) preferredVariant(info.downloads, x.quality)
            else info.downloads.firstOrNull { it.height == x.quality }
        if (choice == null) throw Limit("This quality is unavailable. Choose another download.")
        val current = db.active(key, task) ?: throw CancellationException()
        db.update(current.copy(downloadUrl = choice.url, quality = choice.height))
        return choice.url
    }

    private fun fetch(source: String, x: Transfer) {
        val site = x.downloadUrl.isNotEmpty()
        if (site && !siteMedia(source)) throw Limit("Unexpected video host")
        val offset =
            part.length().takeIf { it > 0 && it < x.size && x.validator.isNotEmpty() } ?: 0L
        val req = Request.Builder().url(source).header("Accept-Encoding", "identity")
        if (offset > 0) req.header("Range", "bytes=$offset-").header("If-Range", x.validator)
        val client = if (site) streamClient else directFiles
        client.newCall(req.build()).execute().use { res ->
            val status = res.code
            if (site && status in listOf(401, 403, 404, 410)) throw LinkExpired()
            if (status >= 500) throw IOException()
            if (status !in listOf(200, 206)) throw Limit("HTTP $status. Use a direct video link.")
            val mime = res.header("Content-Type").orEmpty().substringBefore(';').lowercase()
            if (!mime.startsWith("video/") && mime != "application/octet-stream")
                throw Limit("Link is not a video file")
            val etag = res.header("ETag")?.takeIf { it.startsWith('"') }.orEmpty()
            val start =
                if (status == 206) {
                    if (
                        offset == 0L ||
                            etag != x.validator ||
                            !validRange(res.header("Content-Range"), offset, x.size)
                    )
                        throw Limit("File changed. Remove this transfer and start again.")
                    offset
                } else 0L
            val body = res.body
            copy(
                body.byteStream(),
                if (start > 0) x.size else body.contentLength(),
                start,
                etag,
                true,
            )
        }
    }

    private fun copy(
        input: InputStream,
        total: Long,
        offset: Long,
        validator: String,
        remote: Boolean,
    ) {
        val x = db.active(key, task) ?: throw CancellationException()
        if (total > 0 && part.parentFile!!.usableSpace < total - offset + 16 * MiB)
            throw Limit("Not enough device storage")
        var count = offset
        if (offset == 0L && part.exists() && !part.delete()) throw IOException()
        val running =
            x.copy(
                size = maxOf(0, total),
                done = count,
                validator = validator,
                phase = Phase.Running,
                message = "",
            )
        db.update(running)
        var last = 0L
        val buffer = ByteArray(128 * 1024)
        FileOutputStream(part, offset > 0).use { out ->
            while (true) {
                if (isStopped || db.active(key, task) == null) throw CancellationException()
                val n = input.read(buffer)
                if (n < 0) break
                if (isStopped || db.active(key, task) == null) throw CancellationException()
                count += n
                if (total > 0 && count > total) throw Limit("Invalid file size")
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - last >= 250 || total <= 0) {
                    if (total <= 0 && part.parentFile!!.usableSpace < 16 * MiB)
                        throw Limit("Not enough device storage")
                    if (remote) checkNetwork("https:")
                    db.update(running.copy(done = count))
                    last = now
                }
                out.write(buffer, 0, n)
            }
            out.fd.sync()
        }
        if (total > 0 && count != total) throw EOFException()
        val probe = MediaMetadataRetriever()
        val video =
            try {
                probe.setDataSource(part.path)
                probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
            } catch (_: Exception) {
                false
            } finally {
                probe.release()
            }
        if (!video) {
            part.delete()
            throw Limit("No supported video track")
        }
        if (x.folder.isEmpty()) {
            db.complete(running.copy(done = count))
            return
        }
        val resolver = ctx.contentResolver
        val folder = Uri.parse(x.folder)
        val parent =
            DocumentsContract.buildDocumentUriUsingTree(
                folder,
                DocumentsContract.getTreeDocumentId(folder),
            )
        val mime =
            when (part.inputStream().use { it.read() }) {
                0x1a -> "video/webm"
                else -> "video/mp4"
            }
        val target =
            DocumentsContract.createDocument(
                resolver,
                parent,
                mime,
                "R34V-" + key + "-" + x.quality,
            ) ?: throw Limit("Choose a writable folder and retry.")
        try {
            resolver.openOutputStream(target, "w")?.use { output ->
                part.inputStream().use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        if (isStopped || db.active(key, task) == null) throw CancellationException()
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                    }
                }
            } ?: throw Limit("Can’t write to this folder.")
            db.complete(running.copy(done = count, destination = target.toString()))
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw e
        }
    }
}

private val directFiles by lazy { okhttp3.OkHttpClient.Builder().followSslRedirects(false).build() }
