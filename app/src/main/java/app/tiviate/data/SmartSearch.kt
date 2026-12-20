package app.tiviate.data

import app.tiviate.core.smart.Confidence
import app.tiviate.core.smart.GuideRow
import app.tiviate.core.smart.SmartIndex
import app.tiviate.core.smart.SmartJson
import app.tiviate.core.smart.SmartMatcher
import app.tiviate.core.smart.baseName
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Where Smart Match asks; tests point it at a local server. */
object SmartEndpoints {
    @Volatile var openRouter = "https://openrouter.ai/api/v1"
}

/** A programme Smart Match picked, on the first of the viewer's channels that has it. */
data class SmartHit(val hit: ProgrammeHit, val confidence: Confidence)

data class SmartChannelHit(val channel: ChannelEntity, val confidence: Confidence)

data class SmartFound(val programmes: List<SmartHit>, val channels: List<SmartChannelHit>) {
    val isEmpty get() = programmes.isEmpty() && channels.isEmpty()
    /** Nothing better than a low pick: the screen says "Possibly Related". */
    val onlyLow get() = !isEmpty && programmes.none { it.confidence != Confidence.LOW } && channels.none { it.confidence != Confidence.LOW }
}

/**
 * Sedate TV's Smart Match (Search): the viewer's loose words matched to their own channels and guide by an AI model
 * on OpenRouter, with the viewer's own key (Settings → API keys). Nothing is sent without a key. What is sent: the
 * typed words, the TV's date, time and time zone, and a short list of guide titles and channel names that might fit.
 *
 * The folded guide ([SmartIndex]) is kept for [INDEX_MS] and each answer for [ANSWER_MS], so typing the same words
 * again costs nothing.
 */
class SmartSearch(
    private val db: TiviateDatabase,
    http: OkHttpClient,
    private val settings: SettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val http = http.newBuilder().callTimeout(25, TimeUnit.SECONDS).build()

    /** Smart Match shows only in Sedate TV, and only with a key saved. */
    val available: Flow<Boolean> = settings.settings.map { app.tiviate.BuildConfig.SEDATE && !it.openRouterKey.isNullOrBlank() }

    private class Kept(val playlists: List<Long>, val index: SmartIndex, val names: Map<String, String>)
    private val building = Mutex()
    @Volatile private var kept: Kept? = null
    private val answers = object : LinkedHashMap<String, Pair<Long, SmartFound>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, SmartFound>>?) = size > 40
    }

    /** The folded guide of these playlists from now to a day on, built at most every [INDEX_MS]. */
    private suspend fun index(playlists: List<Long>): Kept = building.withLock {
        val now = clock()
        kept?.takeIf { it.playlists == playlists && now - it.index.builtMs < INDEX_MS }?.let { return it }
        withContext(Dispatchers.Default) {
            val channels = playlists.flatMap { db.channels().visibleBrief(it) }
            val refNames = HashMap<String, MutableList<String>>()
            for (c in channels) c.epgRef?.let { refNames.getOrPut(it) { ArrayList() } += c.name }
            // The day in four-hour parts: one query over a big guide held too much at once on a TV box.
            val rows = ArrayList<GuideRow>()
            var from = now
            while (from < now + DAY_MS) {
                val to = minOf(from + 4 * 3_600_000L, now + DAY_MS)
                db.epg().brief(from, to, onNow = from == now).forEach { p -> if (p.epgRef in refNames) rows += GuideRow(p.epgRef, p.startMs, p.stopMs, p.title, p.description, p.category) }
                from = to
            }
            val names = LinkedHashMap<String, String>()
            for (c in channels) names.getOrPut(baseName(c.name)) { c.name }
            Kept(playlists, SmartIndex.build(rows, channels.map { it.name to it.groupName }, refNames, now), names).also { kept = it }
        }
    }

    /** Builds the folded guide ahead of the first search, so that one does not wait for it. */
    suspend fun warm(playlists: List<Long>) { if (available.first()) runCatching { index(playlists) } }

    /**
     * What the model picks for [query] from [playlists] (the one in use first). Null: no key, or the service could
     * not be asked; the screen then shows nothing.
     */
    suspend fun match(query: String, playlists: List<Long>): SmartFound? {
        val s = settings.settings.first()
        val key = s.openRouterKey?.trim()?.takeIf { it.isNotEmpty() && app.tiviate.BuildConfig.SEDATE } ?: return null
        val model = s.smartModel?.trim()?.takeIf { it.isNotEmpty() } ?: SMART_MODEL
        val asked = query.trim().lowercase() + "|" + playlists.joinToString(",") + "|" + model
        val now = clock()
        synchronized(answers) { answers[asked]?.takeIf { now - it.first < ANSWER_MS }?.let { return it.second } }
        val k = index(playlists)
        val result = SmartMatcher { system, user, maxTokens -> chat(key, model, system, user, maxTokens) }.match(query.trim(), k.index, now, TimeZone.getDefault()) ?: return null
        val found = withContext(Dispatchers.Default) {
            val programmes = result.programmes.mapIndexedNotNull { i, p ->
                val channel = playlists.firstNotNullOfOrNull { pid -> db.channels().byEpgRefs(pid, p.refs).firstOrNull() } ?: return@mapIndexedNotNull null
                SmartHit(ProgrammeHit(ProgrammeEntity(id = -1L - i, sourceId = 0, epgRef = channel.epgRef ?: p.refs.first(), startMs = p.startMs, stopMs = p.stopMs, title = p.title, generation = 0), channel), p.confidence)
            }
            val channels = result.channels.mapNotNull { c ->
                val name = k.names[c.name] ?: c.name
                playlists.firstNotNullOfOrNull { pid -> db.channels().byNames(pid, listOf(name)).firstOrNull() }?.let { SmartChannelHit(it, c.confidence) }
            }
            SmartFound(programmes, channels)
        }
        synchronized(answers) { answers[asked] = now to found }
        return found
    }

    /** One chat request; the coroutine's cancelling (the viewer typed on) cancels the request. */
    private suspend fun chat(key: String, model: String, system: String, user: String, maxTokens: Int): String? {
        val request = Request.Builder().url("${SmartEndpoints.openRouter}/chat/completions")
            .header("Authorization", "Bearer $key").header("X-Title", app.tiviate.APP_NAME)
            .post(SmartJson.request(model, system, user, maxTokens).toRequestBody("application/json".toMediaType())).build()
        val body = suspendCancellableCoroutine<String?> { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resume(null) }
                override fun onResponse(call: Call, response: Response) {
                    val text = response.use { r -> if (r.isSuccessful) runCatching { r.body?.string() }.getOrNull() else { EventLog.problem("Smart Match", "the service answered ${r.code}"); null } }
                    if (cont.isActive) cont.resume(text)
                }
            })
        }
        return body?.let(SmartJson::content)
    }

    /** Whether OpenRouter accepts the saved key: a request that costs nothing. */
    suspend fun check(): MetaRepository.KeyCheck = withContext(Dispatchers.IO) {
        val key = settings.settings.first().openRouterKey?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext MetaRepository.KeyCheck.Missing
        try {
            http.newCall(Request.Builder().url("${SmartEndpoints.openRouter}/key").header("Authorization", "Bearer $key").build()).execute().use { r ->
                when {
                    r.isSuccessful -> MetaRepository.KeyCheck.Works
                    r.code == 401 || r.code == 403 -> MetaRepository.KeyCheck.Rejected
                    else -> MetaRepository.KeyCheck.Failed("HTTP ${r.code}")
                }
            }
        } catch (e: IOException) {
            MetaRepository.KeyCheck.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        const val DAY_MS = 86_400_000L
        /** The folded guide is built again after half an hour. */
        const val INDEX_MS = 30 * 60_000L
        /** The same words within ten minutes get the same answer, with no request. */
        const val ANSWER_MS = 10 * 60_000L
        /** The viewer stopped typing this long ago before the model is asked, and typed at least [MIN_LENGTH] letters. */
        const val TYPING_MS = 1_500L
        const val MIN_LENGTH = 3
    }
}
