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
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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
) {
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

    private fun put(x: Transfer) {
        store.edit().putString(x.key, x.encode()).apply()
        mutable.value = mutable.value + (x.key to x)
    }

    @Synchronized
    fun start(c: Clip, quality: Int, offered: String = "") {
        val old = mutable.value[c.id]
        val address = offered.ifEmpty { old?.downloadUrl.orEmpty() }
        if (c.site) require(livePage(c.uri) && siteMedia(address))
        else require(address.isEmpty() && (c.sample || c.remote || c.uri.startsWith("content://")))
        if (old != null && old.phase !in listOf(Phase.Paused, Phase.Failed, Phase.Waiting)) return
        val q = old?.quality ?: if (c.sample || c.site) quality else 0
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
            (old ?: Transfer(c.id, q, "", Phase.Queued)).copy(
                work = job.id.toString(),
                downloadUrl = address,
                phase = Phase.Queued,
                message = "",
            )
        )
        manager.enqueueUniqueWork("copy-" + c.id, ExistingWorkPolicy.REPLACE, job)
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
        manager.cancelUniqueWork("copy-$key")
        mutable.value = mutable.value - key
        store.edit().remove(key).apply()
        file(key, true).delete()
        file(key).delete()
    }

    @Synchronized
    fun active(key: String, id: String) =
        mutable.value[key]?.takeIf { it.work == id && it.phase != Phase.Ready }

    @Synchronized
    fun update(x: Transfer) {
        if (active(x.key, x.work) == null) throw CancellationException()
        val quota = app.prefs().getInt("quota", 3) * 1024L * MiB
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
        if (!file(x.key, true).renameTo(file(x.key))) throw IOException()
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
                val source =
                    if (x.downloadUrl.isNotEmpty()) x.downloadUrl
                    else if (key.startsWith("demo") && x.quality != 0) {
                        val art = key.removePrefix("demo").toInt()
                        samples[art].source(x.quality)
                    } else {
                        val clips = org.json.JSONArray(ctx.prefs().getString("clips", "[]")!!)
                        (0 until clips.length())
                            .map(clips::getJSONObject)
                            .firstOrNull { it.getString("id") == key }
                            ?.getString("url") ?: throw Limit("Source removed")
                    }
                checkNetwork(source)
                try {
                    setForeground(foreground())
                } catch (_: IllegalStateException) {
                    /* Use regular job time if background start is denied. */
                }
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
                            (x.downloadUrl.isNotEmpty() && linkType(source) == LinkType.Site) ->
                            fetch(source, active)
                        else -> throw Limit("Unsupported source")
                    }
                }
                Result.success()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val retry =
                    e is WaitForWifi || (e is IOException && e !is Limit && runAttemptCount < 3)
                val message =
                    when (e) {
                        is WaitForWifi -> "Waiting for Wi-Fi"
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

    private fun checkNetwork(source: String) {
        if (
            source.startsWith("https:", true) &&
                ctx.prefs().getBoolean("setting:Wi-Fi only", true) &&
                !ctx.wifiAvailable()
        )
            throw WaitForWifi()
    }

    // Resume only when the server validates the old entity and the whole remaining range.
    // A full 200 response replaces the partial file instead of appending to it.
    private fun fetch(source: String, x: Transfer, redirects: Int = 0) {
        val resume =
            part.length().takeIf { it > 0 && it < x.size && x.validator.isNotEmpty() } ?: 0L
        if (x.downloadUrl.isNotEmpty() && !siteMedia(source)) throw Limit("Unexpected video host")
        val conn = URL(source).openConnection() as HttpURLConnection
        if (x.downloadUrl.isNotEmpty()) conn.setRequestProperty("Referer", site())
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (resume > 0) {
                conn.setRequestProperty("Range", "bytes=$resume-")
                conn.setRequestProperty("If-Range", x.validator)
            }
            val status = conn.responseCode
            if (x.downloadUrl.isNotEmpty() && status in listOf(301, 302, 303, 307, 308)) {
                val location =
                    conn.getHeaderField("Location") ?: throw Limit("Missing download location")
                val next = URL(conn.url, location).toString()
                if (redirects >= 4 || !siteMedia(next)) throw Limit("Invalid download redirect")
                conn.disconnect()
                return fetch(next, x, redirects + 1)
            }
            if (x.downloadUrl.isNotEmpty() && status in listOf(401, 403, 404, 410))
                throw Limit("Link unavailable. Remove this transfer and choose Download again.")
            if (status >= 500) throw IOException()
            if (status !in listOf(200, 206)) throw Limit("HTTP $status. Use a direct media link.")
            val type = conn.contentType.orEmpty().substringBefore(';').lowercase()
            if (!type.startsWith("video/") && type != "application/octet-stream")
                throw Limit("Link is not a video file")
            val etag = conn.getHeaderField("ETag")?.takeIf { it.startsWith('"') } ?: ""
            val offset =
                if (status == 206) {
                    if (
                        resume == 0L ||
                            etag != x.validator ||
                            !validRange(conn.getHeaderField("Content-Range"), resume, x.size)
                    )
                        throw Limit("File changed. Remove this transfer and start again.")
                    resume
                } else 0L
            conn.inputStream.use {
                copy(it, if (offset > 0) x.size else conn.contentLengthLong, offset, etag, true)
            }
        } finally {
            conn.disconnect()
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
        db.complete(running.copy(done = count))
    }
}
