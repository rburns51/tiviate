package app.tiviate.data

import android.content.Context
import android.os.Build
import app.tiviate.BuildConfig
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * "Send a report to the developer" (owner, 4 Dec 2026): the report goes to Tiviate's relay (report-relay/ in the
 * source), which files it in the developer's private reports repository. Only when the viewer sends it, or turned on
 * automatic crash reports. What it holds: see PRIVACY.md.
 */
object Reports {
    /** The relay; empty until it runs, and then only Send logs (the share sheet) is offered. */
    const val RELAY = "https://tiviate-reports.tiviate-report-relay.workers.dev"

    /** The relay in use (tests point it at their own server). */
    @Volatile var relay: String = relayFor(BuildConfig.SEDATE)

    /** Sedate TV (gradle -Psedate) is a fork: nothing goes to Tiviate's developer, so no relay and no report rows. */
    internal fun relayFor(sedate: Boolean): String = if (sedate) "" else RELAY

    val available: Boolean get() = relay.isNotEmpty()

    /** Sends a [kind] ("report" or "crash") report with the viewer's [note]; the report's number, or an [IOException]. */
    suspend fun send(context: Context, http: OkHttpClient, kind: String, note: String): Int {
        if (!available) throw IOException("No report relay in this build")
        val log = Logs.reportText(context, maxSystemLog = 60_000).takeLast(200_000)
        val number = post(http, relay, kind, note, log, BuildConfig.VERSION_NAME, Build.VERSION.RELEASE, "${Build.MANUFACTURER} ${Build.MODEL}")
        Logs.forgetCrash(context.filesDir)
        EventLog.note("Report", "sent as number $number")
        return number
    }

    /**
     * Something went wrong that Tiviate noticed itself (a stream it can't decode, a broken search index): with
     * "Send crash and problem reports automatically" on, it goes to the developer, at most one a day per device.
     */
    suspend fun sendProblem(context: Context, http: OkHttpClient, note: String) {
        if (!available || !problemDue(context.filesDir, System.currentTimeMillis())) return
        problemSent(context.filesDir, System.currentTimeMillis()) // before sending: a failing relay isn't asked again and again
        runCatching { send(context, http, "problem", note) }
    }

    internal fun problemDue(dir: java.io.File, nowMs: Long): Boolean =
        java.io.File(dir, LAST_PROBLEM).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull()?.let { nowMs - it >= DAY } ?: true

    internal fun problemSent(dir: java.io.File, nowMs: Long) {
        runCatching { java.io.File(dir, LAST_PROBLEM).writeText(nowMs.toString()) }
    }

    private const val LAST_PROBLEM = "last-problem-report"
    private const val DAY = 86_400_000L

    internal suspend fun post(
        http: OkHttpClient, relay: String, kind: String, note: String, log: String, version: String, android: String, device: String,
    ): Int = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("kind", kind).put("version", version).put("android", android).put("device", device)
            .put("note", Logs.clean(note).take(2_000)).put("log", log)
            .toString().toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url("$relay/report").post(body).build()).execute().use { response ->
            val text = response.body.string()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (!response.isSuccessful) throw IOException(json?.optString("error")?.takeIf { it.isNotEmpty() } ?: "HTTP ${response.code}")
            json?.optInt("number", 0)?.takeIf { it > 0 } ?: throw IOException("The relay gave no report number")
        }
    }
}
