package app.tiviate.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/** A newer Tiviate on GitHub Releases. */
data class Release(val version: String, val apkUrl: String, val apkSize: Long, val notes: String)

/**
 * Updates for sideloaded installs: asks the project's GitHub Releases for the latest version, downloads
 * its APK and hands it to the system installer. Nothing else is sent — just one request to GitHub.
 */
object UpdateChecker {
    /** Sedate TV (gradle -Psedate) takes its updates from Robert's fork; every other build from Tiviate's. */
    internal fun repo(sedate: Boolean): String = if (sedate) "rburns51/tiviate" else "Amitk2108/tiviate"

    val LATEST_URL = "https://api.github.com/repos/${repo(app.tiviate.BuildConfig.SEDATE)}/releases/latest"
    private const val DAY_MS = 24 * 3_600_000L

    val RELEASES_URL = "https://api.github.com/repos/${repo(app.tiviate.BuildConfig.SEDATE)}/releases?per_page=10"

    /**
     * True when [remote] is newer than [current]. Releases are x.y.z; test builds x.y.z-test.N (GitHub pre-releases), offered
     * only with [testBuilds] ("Test builds" in Settings). A release beats its own test builds.
     */
    fun isNewer(remote: String, current: String, testBuilds: Boolean = false): Boolean {
        val r = parts(remote) ?: return false
        val c = parts(current) ?: return false
        if (r.second != null && !testBuilds) return false
        for (i in 0 until maxOf(r.first.size, c.first.size)) {
            val a = r.first.getOrElse(i) { 0 }
            val b = c.first.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        val rt = r.second
        val ct = c.second
        return when {
            rt == null -> ct != null
            ct == null -> false
            else -> rt > ct
        }
    }

    /** x.y.z → (numbers, null); x.y.z-test.N → (numbers, N); anything else → null. */
    private fun parts(v: String): Pair<List<Int>, Int?>? {
        val m = Regex("""^[vV]?(\d+(?:\.\d+)*)(?:-test\.(\d+))?$""").matchEntire(v.trim()) ?: return null
        return m.groupValues[1].split('.').map { it.toInt() } to m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt()
    }

    fun dueForCheck(enabled: Boolean, lastCheckAt: Long, nowMs: Long): Boolean = enabled && nowMs - lastCheckAt >= DAY_MS

    /** Offer [remote] unless the viewer chose "Later" for exactly that version. */
    fun shouldOffer(remote: String, current: String, skipped: String?, testBuilds: Boolean = false): Boolean =
        isNewer(remote, current, testBuilds) && remote.removePrefix("v") != skipped?.removePrefix("v")

    /** The latest release from GitHub's JSON, or null for drafts, pre-releases or a release without an APK. */
    fun parseLatest(json: String): Release? = runCatching { release(JSONObject(json), testBuilds = false) }.getOrNull()

    /** The newest release in GitHub's list (newest first); with [testBuilds], pre-releases count too. */
    fun parseNewest(json: String, testBuilds: Boolean): Release? = runCatching {
        val list = org.json.JSONArray(json)
        (0 until list.length()).firstNotNullOfOrNull { release(list.getJSONObject(it), testBuilds) }
    }.getOrNull()

    private fun release(o: JSONObject, testBuilds: Boolean): Release? {
        if (o.optBoolean("draft") || (o.optBoolean("prerelease") && !testBuilds)) return null
        val tag = o.getString("tag_name").removePrefix("v")
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                return Release(tag, a.getString("browser_download_url"), a.optLong("size"), o.optString("body"))
            }
        }
        return null
    }

    suspend fun latest(http: OkHttpClient, testBuilds: Boolean = false): Release? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(if (testBuilds) RELEASES_URL else LATEST_URL).header("Accept", "application/vnd.github+json").build()
            http.newCall(req).execute().use {
                if (!it.isSuccessful) null else if (testBuilds) parseNewest(it.body.string(), testBuilds = true) else parseLatest(it.body.string())
            }
        }.getOrNull()
    }

    /** Downloads the APK into the app's cache; [onProgress] gets 0–100. */
    suspend fun download(context: Context, http: OkHttpClient, release: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, "Tiviate-${release.version}.apk")
        http.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code}" }
            val total = resp.body.contentLength().takeIf { it > 0 } ?: release.apkSize
            resp.body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                        if (pct != last) { last = pct; onProgress(pct) }
                    }
                }
            }
            if (release.apkSize > 0) check(file.length() == release.apkSize) { "Incomplete download" }
        }
        file
    }

    /**
     * Opens the system installer for [apk]. On Android 8+ the TV first needs "Install unknown apps" for
     * Tiviate: when it isn't granted yet, that settings page opens instead and this returns false.
     */
    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val pages = listOf(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS), // Fire OS: Developer options → Install unknown apps
                Intent(Settings.ACTION_SETTINGS),
            )
            for (page in pages) {
                if (runCatching { context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) break
            }
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }
}
