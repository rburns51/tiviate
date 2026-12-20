package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.match.EventChannels
import app.tiviate.core.match.GuideFiller
import app.tiviate.core.match.SportsGames
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sports and Radar on an extract of a real guide (channels.jsonl, programmes.jsonl), kept outside the project: its folder
 * in the system property or environment variable SEDATE_GUIDE_EXTRACT. Skipped without it.
 */
@RunWith(AndroidJUnit4::class)
class GuideReplayTest {

    private val dir = (System.getProperty(KEY) ?: System.getenv(KEY))?.let(::File)

    @Test
    fun sportsAndRadarOnARealGuide() = runBlocking {
        assumeTrue("set $KEY to the extract's folder", dir != null && File(dir, "programmes.jsonl").exists())
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java).allowMainThreadQueries().build()
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        val src = db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))
        val channels = File(dir, "channels.jsonl").readLines().filter { it.isNotBlank() }.map { line ->
            val j = JSONObject(line)
            val sort = j.getInt("sortIndex")
            ChannelEntity(
                playlistId = pid, stableKey = "k$sort", number = sort, name = j.getString("name"), groupName = j.optString("group").ifEmpty { null },
                logoUrl = null, streamUrl = "s$sort", tvgId = null, tvgName = null, userAgent = null, referrer = null,
                epgRef = j.optString("epgRef").ifEmpty { null }?.let { "$src:$it" }, logoFallback = null, catchupDays = null, sortIndex = sort, syncStamp = 1,
            )
        }
        db.channels().insertAll(channels)
        File(dir, "programmes.jsonl").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                val j = JSONObject(line)
                val categories = j.optJSONArray("categories")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
                ProgrammeEntity(
                    sourceId = src, epgRef = "$src:${j.getString("epgRef")}", startMs = j.getLong("startMs"), stopMs = j.getLong("stopMs"),
                    title = j.getString("title"), subtitle = j.text("subtitle"), description = j.text("description"),
                    category = categories.joinToString("\u001F").ifEmpty { null }, episode = if (j.optBoolean("hasEpisode")) "1" else null,
                    generation = 0, isNew = j.optBoolean("isNew"), isLive = j.optBoolean("isLive"), eventUid = j.text("eventUid"),
                )
            }.chunked(5000).forEach { db.epg().insertProgrammes(it) }
        }
        val names = channels.groupBy({ it.epgRef }, { it.name })
        for (at in listOf("2026-12-19T20:00:00Z", "2026-12-20T01:10:00Z", "2026-12-20T18:30:00Z", "2026-12-22T01:30:00Z")) {
            val now = Instant.parse(at).toEpochMilli()
            val found = SportsFinder(db, clock = { now }, guideVersion = { now }).find(pid)
            println("== $at sports: on now ${found.onNow.size} by tier ${found.onNow.groupingBy { it.tier }.eachCount().toSortedMap()}, later ${found.later.size}")
            found.onNow.take(25).forEach { g ->
                println("  ${g.tier} ${Instant.ofEpochMilli(g.programme.startMs).toString().substring(11, 16)} ${g.title.take(60)} | ${g.channels.size} | ${g.channels.first().name}")
            }
            val onCards = found.onNow.flatMapTo(HashSet()) { g -> g.channels.map { it.id } }
            val candidates = db.channels().eventCandidates(pid).filter { EventChannels.isEventGroup(it.groupName) && EventChannels.isEvent(it.name) }
            val kept = found.events.mapTo(HashSet()) { it.id }
            println("  events kept ${kept.size} of ${candidates.size}: on a game's card ${candidates.count { it.id in onCards }}, " +
                "placeholder or past the first 100 ${candidates.count { it.id !in onCards && it.id !in kept }}")
            for (g in found.onNow + found.later) {
                assertFalse("placeholder: ${g.title}", GuideFiller.isFiller(g.title, null, emptyList(), emptyList()))
                val p = g.programme
                assertFalse("slot: ${p.title}", GuideFiller.isFiller(p.title, p.description, names[p.epgRef].orEmpty(), p.show().categories))
            }
            val radar = RadarFinder(db, clock = { now }).find(pid)
            val shown = radar.of(null)
            println("  radar: started ${radar.started.size}, soon ${radar.soon.size}; shown ${shown.started.size} + ${shown.soon.size}, by tier " +
                (shown.started + shown.soon).groupingBy { radar.tier(it) }.eachCount().toSortedMap())
            (shown.started + shown.soon).forEach { h ->
                println("    r${radar.tier(h)} ${Instant.ofEpochMilli(h.programme.startMs).toString().substring(11, 16)} ${GuideFiller.clean(h.programme.title).replace("\n", " / ").take(50)} | ${radar.carriers(h)} | ${h.channel.name}")
            }
            fun cards(vararg words: String) = found.onNow.filter { g -> words.all { g.title.contains(it, ignoreCase = true) } }
            when (at) {
                "2026-12-19T20:00:00Z" -> {
                    assertEquals(1, cards("Argonauts at Wolves").size)
                    assertEquals(1, cards("Wolves at Argonauts").size)
                }
                "2026-12-20T18:30:00Z" -> {
                    val game = cards("Arsenal", "Man").filter { "review" !in it.title.lowercase() }
                    println("  Arsenal v Manchester United on: ${game.flatMap { it.channels }.map { it.name }}")
                    assertEquals(1, game.size)
                    assertTrue(game.single().channels.size >= 4)
                }
                "2026-12-22T01:30:00Z" -> {
                    val game = cards("Patriots", "Chiefs")
                    assertEquals(1, game.size)
                    assertTrue(game.single().channels.size >= 5)
                }
            }
            // Sky Sports News, a studio show named as its channel, stays.
            val sky = channels.first { it.name == "SKY SPORTS NEWS" }
            val skyNow = db.epg().programmesFor(listOf(sky.epgRef!!), now, now + 1).firstOrNull { it.startMs <= now }
            if (skyNow != null && GuideFiller.clean(skyNow.title) == "Sky Sports News") {
                assertTrue(found.onNow.any { g -> g.tier == SportsGames.STUDIO && g.channels.any { it.id == sky.id || it.name == sky.name } })
            }
        }
        db.close()
    }

    private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).ifEmpty { null }

    private companion object { const val KEY = "SEDATE_GUIDE_EXTRACT" }
}
