package dev.r34v.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.work.*
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal const val releases = "https://api.github.com/repos/joy-arz/R34V/releases/latest"

internal data class AppRelease(
    val version: String,
    val url: String,
    val hash: String,
    val size: Long,
)

internal fun newer(candidate: String, installed: String): Boolean {
    fun parts(s: String) = s.removePrefix("v").split('.').map { it.toIntOrNull() ?: -1 }
    val a = parts(candidate)
    val b = parts(installed)
    if (a.size != 3 || b.size != 3 || a.any { it < 0 } || b.any { it < 0 }) return false
    return a.indices.firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } ?: false
}

internal fun parseRelease(obj: JSONObject): AppRelease {
    require(!obj.optBoolean("draft") && !obj.optBoolean("prerelease"))
    val tag = obj.getString("tag_name")
    require(Regex("v[0-9]+[.][0-9]+[.][0-9]+").matches(tag))
    val version = tag.drop(1)
    val name = "R34V-$version.apk"
    val assets = obj.getJSONArray("assets")
    val file =
        (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .first { it.getString("name") == name && it.getString("state") == "uploaded" }
    val url = file.getString("browser_download_url")
    require(url == "https://github.com/joy-arz/R34V/releases/download/$tag/$name")
    val hash = file.getString("digest").removePrefix("sha256:")
    require(hash.matches(Regex("[0-9a-f]{64}")) && file.getLong("size") in 1..200 * MiB)
    return AppRelease(version, url, hash, file.getLong("size"))
}

private val updateClient =
    OkHttpClient.Builder().followSslRedirects(false).callTimeout(3, TimeUnit.MINUTES).build()

private fun gitRequest(url: String) = Request.Builder().url(url).header("User-Agent", AGENT).build()

internal suspend fun checkRelease(ctx: Context): AppRelease =
    withContext(Dispatchers.IO) {
        updateClient.newCall(gitRequest(releases)).execute().use { res ->
            Diagnostics.record(Event.UPDATE, http = res.code)
            if (!res.isSuccessful)
                throw SiteError("GitHub returned HTTP " + res.code + ". Try again later.")
            val release = parseRelease(JSONObject(res.body!!.string()))
            ctx.prefs()
                .edit()
                .putString("latestRelease", release.version)
                .putLong("lastUpdateCheck", System.currentTimeMillis())
                .apply()
            release
        }
    }

@Suppress("DEPRECATION")
internal fun verifyPackage(ctx: Context, file: File, release: AppRelease) {
    val pm = ctx.packageManager
    val own = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES)
    val apk =
        pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
            ?: error("Invalid package")
    require(
        apk.packageName == ctx.packageName &&
            apk.versionName == release.version &&
            apk.versionCode > own.versionCode
    )
    require(!own.signatures.isNullOrEmpty() && apk.signatures?.toSet() == own.signatures?.toSet())
}

internal suspend fun fetchUpdate(ctx: Context, release: AppRelease): File =
    withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val file = File(dir, "R34V-" + release.version + ".apk")
        val part = File.createTempFile("update", ".apk", dir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            updateClient.newCall(gitRequest(release.url)).execute().use { response ->
                require(response.isSuccessful && response.request.url.isHttps)
                var bytes = 0L
                response.body!!.byteStream().use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            bytes += n
                            require(bytes <= release.size)
                            digest.update(buffer, 0, n)
                            out.write(buffer, 0, n)
                        }
                        require(bytes == release.size)
                    }
                }
            }
            require(digest.digest().joinToString("") { "%02x".format(it) } == release.hash)
            verifyPackage(ctx, part, release)
            require(part.renameTo(file))
            file
        } finally {
            part.delete()
        }
    }

class ReleaseWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (!applicationContext.prefs().getBoolean("setting:Automatic update checks", false))
            return Result.success()
        return try {
            checkRelease(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

private fun scheduleUpdates(ctx: Context, on: Boolean) {
    val wm = WorkManager.getInstance(ctx)
    if (!on) {
        wm.cancelUniqueWork("release-check")
        return
    }
    val request =
        PeriodicWorkRequestBuilder<ReleaseWorker>(24, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setInitialDelay(24, TimeUnit.HOURS)
            .build()
    wm.enqueueUniquePeriodicWork("release-check", ExistingPeriodicWorkPolicy.UPDATE, request)
}

@Composable
internal fun Updates() {
    val ctx = LocalContext.current
    val v = LocalLibrary.current
    val scope = rememberCoroutineScope()
    val permission =
        androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
        ) {
            (ctx as? MainActivity)?.picking = false
        }
    var info by remember { mutableStateOf<AppRelease?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun check() {
        if (busy) return
        busy = true
        message = "Checking GitHub…"
        scope.launch {
            try {
                val latest = checkRelease(ctx)
                if (latest != info) apk = null
                info = latest
                message =
                    if (newer(latest.version, BuildConfig.VERSION_NAME))
                        "Available · " + latest.version + " · " + bytes(latest.size)
                    else "You’re up to date. Latest release · " + latest.version
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message =
                    if (e is SiteError) e.message.orEmpty()
                    else "Couldn’t check GitHub. Check your connection."
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(Unit) { check() }
    MemberColumn {
        Section("R34V " + BuildConfig.VERSION_NAME)
        Label(
            "Updates come from joy-arz/R34V on GitHub. Android will ask before installation.",
            15,
            Muted,
        )
        SwitchRow(
            "Automatic update checks",
            v.enabled("Automatic update checks"),
            "Check daily and show available updates in Settings.",
        ) { on ->
            v.set("Automatic update checks", on)
            scheduleUpdates(ctx, on)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Label(message, 15)
        if (!busy) Pill("Check again", image = icons.Refresh) { check() }
        val latest = info
        if (!busy && latest != null && newer(latest.version, BuildConfig.VERSION_NAME)) {
            if (apk == null)
                Primary("Download update") {
                    busy = true
                    message = "Downloading and verifying…"
                    scope.launch {
                        try {
                            apk = fetchUpdate(ctx, latest)
                            message = "Verified · " + latest.version
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            message =
                                "Download or signature check failed. Install only a release signed by the same key."
                        } finally {
                            busy = false
                        }
                    }
                }
            else
                Primary("Install update") {
                    runCatching {
                            if (!ctx.packageManager.canRequestPackageInstalls()) {
                                ctx.note("Allow installation, then return and tap Install update.")
                                (ctx as? MainActivity)?.picking = true
                                permission.launch(
                                    Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:" + ctx.packageName),
                                    )
                                )
                            } else {
                                val uri =
                                    FileProvider.getUriForFile(
                                        ctx,
                                        ctx.packageName + ".updates",
                                        apk!!,
                                    )
                                ctx.startActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(
                                            uri,
                                            "application/vnd.android.package-archive",
                                        )
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                )
                            }
                        }
                        .onFailure {
                            (ctx as? MainActivity)?.picking = false
                            ctx.note("Android couldn’t start the installer.")
                        }
                }
        }
    }
}
