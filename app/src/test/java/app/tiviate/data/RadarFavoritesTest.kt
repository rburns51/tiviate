package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.core.match.ProgrammeKind
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.ProgrammeEntity
import app.tiviate.data.db.TiviateDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Discussion 151: Radar's "Favorites only" keeps the shows on the viewer's favourite channels. */
@RunWith(AndroidJUnit4::class)
class RadarFavoritesTest {

    private val hour = 3_600_000L
    private val at = 10 * 86_400_000L

    private fun channel(name: String, sort: Int, pid: Long = 1, ref: String = "1:$name", hidden: Boolean = false) = ChannelEntity(
        playlistId = pid, stableKey = name, number = sort, name = name, groupName = "G", logoUrl = null, streamUrl = "s$name",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = ref, logoFallback = null,
        catchupDays = null, sortIndex = sort, syncStamp = 1, hidden = hidden,
    )

    private fun show(id: Long, title: String, start: Long, ref: String = "1:x", category: String? = null) = ProgrammeEntity(
        id = id, sourceId = 1, epgRef = ref, startMs = start, stopMs = start + hour, title = title, category = category, generation = 0,
    )

    private fun titles(r: RadarNow) = r.started.map { it.programme.title } to r.soon.map { it.programme.title }

    /** Two channels, one a favourite: a film and a news show each, one started and one to come. */
    private fun sample(favorites: Set<String> = setOf("Fav")): RadarNow {
        val fav = channel("Fav", 1)
        val other = channel("Other", 2)
        val started = listOf(ProgrammeHit(show(1, "Fav Film", at - 5 * 60_000L), fav), ProgrammeHit(show(2, "Other Film", at - 10 * 60_000L), other))
        val soon = listOf(ProgrammeHit(show(3, "Other News", at + 10 * 60_000L), other), ProgrammeHit(show(4, "Fav News", at + 20 * 60_000L), fav))
        val kinds = mapOf(1L to setOf(ProgrammeKind.MOVIES), 2L to setOf(ProgrammeKind.MOVIES), 3L to setOf(ProgrammeKind.NEWS), 4L to setOf(ProgrammeKind.NEWS))
        return RadarNow(started, soon, kinds, favorites)
    }

    @Test
    fun offKeepsEveryChannelAndOnKeepsOnlyFavourites() {
        val r = sample()
        assertEquals(listOf("Fav Film", "Other Film") to listOf("Other News", "Fav News"), titles(r.of(null)))
        assertEquals(listOf("Fav Film", "Other Film") to listOf("Other News", "Fav News"), titles(r.of(null, favoritesOnly = false)))
        assertEquals(listOf("Fav Film") to listOf("Fav News"), titles(r.of(null, favoritesOnly = true)))
        assertTrue(r.hasFavorites)
    }

    @Test
    fun favouritesOnlyCombinesWithAKindAndTheCountsFollow() {
        val r = sample()
        assertEquals(listOf("Fav Film") to emptyList<String>(), titles(r.of(ProgrammeKind.MOVIES, favoritesOnly = true)))
        assertEquals(emptyList<String>() to listOf("Fav News"), titles(r.of(ProgrammeKind.NEWS, favoritesOnly = true)))
        assertEquals(4, r.count(null))
        assertEquals(2, r.count(null, favoritesOnly = true))
        assertEquals(1, r.count(ProgrammeKind.MOVIES, favoritesOnly = true))
        assertEquals(0, r.count(ProgrammeKind.SPORTS, favoritesOnly = true))
        // A list picked once can be narrowed again: the favourites travel with it.
        assertEquals(1, r.of(null, favoritesOnly = true).count(ProgrammeKind.NEWS, favoritesOnly = true))
    }

    @Test
    fun noFavouritesAtAllShowsNothingAndSaysSo() {
        val r = sample(favorites = emptySet())
        assertFalse(r.hasFavorites)
        assertEquals(emptyList<String>() to emptyList<String>(), titles(r.of(null, favoritesOnly = true)))
        assertEquals(0, r.count(null, favoritesOnly = true))
        // Off, the list is as before.
        assertEquals(4, r.count(null))
    }

    @Test
    fun favouritesWithNothingOnShowNothingButStillHaveFavourites() {
        val r = sample(favorites = setOf("Quiet"))
        assertTrue(r.hasFavorites)
        assertEquals(0, r.count(null, favoritesOnly = true))
        assertEquals(0, r.count(ProgrammeKind.MOVIES, favoritesOnly = true))
    }

    @Test
    fun anEmptyRadarIsSafe() {
        val r = RadarNow(emptyList(), emptyList())
        assertFalse(r.hasFavorites)
        assertEquals(0, r.count(null, favoritesOnly = true))
        assertEquals(0, r.count(ProgrammeKind.KIDS))
    }

    /** The cap of shows per list comes after the favourites: one far down a busy list still shows, in its place by start. */
    @Test
    fun theCapComesAfterTheFavourites() {
        val others = (1..100).map { ProgrammeHit(show(it.toLong(), "Other $it", at + it * 60_000L), channel("Other $it", it + 1)) }
        val fav = ProgrammeHit(show(500, "Fav Late", at + 110 * 60_000L), channel("Fav", 200))
        val r = RadarNow(emptyList(), others + fav, emptyMap(), setOf("Fav"))
        assertEquals(60, r.of(null).soon.size)
        assertEquals("Fav Late", r.of(null).soon.last().programme.title)
        assertEquals(listOf("Fav Late"), r.of(null, favoritesOnly = true).soon.map { it.programme.title })
    }

    /** Of a busy list, the best shows fill the places (a live game on many stations first), then read by start. */
    @Test
    fun theBestShowsFillThePlacesInTheirOrder() {
        val others = (1..100).map { ProgrammeHit(show(it.toLong(), "Other $it", at + it * 60_000L), channel("Other $it", it + 1)) }
        val game = ProgrammeHit(show(500, "Game", at + 100 * 60_000L), channel("Sport", 300))
        val tiers = others.associate { it.programme.id to app.tiviate.core.match.RadarRank.SHOW } + (500L to app.tiviate.core.match.RadarRank.LIVE_GAME)
        val r = RadarNow(emptyList(), others + game, tiers = tiers, carriers = mapOf(90L to 5))
        val soon = r.of(null).soon
        assertTrue(soon.any { it.programme.title == "Game" } && soon.any { it.programme.title == "Other 90" })
        assertEquals(soon.sortedBy { it.programme.startMs }, soon)
        assertEquals("Other 1", soon.first().programme.title)
        assertEquals(5, r.carriers(soon.first { it.programme.id == 90L }))
    }

    /** The same show on many stations is one row, on the best placed one; placeholders are left out. */
    @Test
    fun oneRowPerShowAndNoPlaceholders() = runBlocking {
        val (pid, src) = playlist()
        db.channels().insertAll(listOf(channel("A", 1, pid, "$src:a"), channel("B", 2, pid, "$src:b"), channel("C", 3, pid, "$src:c")))
        db.epg().insertProgrammes(
            listOf(
                ProgrammeEntity(sourceId = src, epgRef = "$src:b", startMs = at + 60_000L, stopMs = at + hour, title = "NFL Football\nRavens at Steelers", description = "(HD) Game.", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:a", startMs = at + 60_000L, stopMs = at + hour, title = "NFL Football \u1D3A\u1D49\u02B7\nRavens at Steelers", description = "Game.", generation = 0),
                ProgrammeEntity(sourceId = src, epgRef = "$src:c", startMs = at + 60_000L, stopMs = at + hour, title = "Signing Off", generation = 0),
            ),
        )
        val found = RadarFinder(db, clock = { at }).find(pid)
        assertEquals(listOf("A"), found.soon.map { it.channel.name })
        assertEquals(2, found.carriers(found.soon.single()))
        assertEquals(1, found.count(null))
    }

    @Test
    fun anEmptyRadarSaysWhyAsTheSwitchIs() {
        val off = app.tiviate.ui.search.radarEmptyText(favoritesOnly = false, hasFavorites = true)
        val none = app.tiviate.ui.search.radarEmptyText(favoritesOnly = true, hasFavorites = false)
        val quiet = app.tiviate.ui.search.radarEmptyText(favoritesOnly = true, hasFavorites = true)
        // Sedate TV words this line its own way (its English overrides); Tiviate keeps the original.
        assertTrue(off.startsWith(if (app.tiviate.BuildConfig.SEDATE) "No programs in this time range." else "Nothing in your TV guide"))
        assertEquals(off, app.tiviate.ui.search.radarEmptyText(favoritesOnly = false, hasFavorites = false))
        assertTrue(none.startsWith("You have no favorite channels yet.") && none.contains("Add to Favorites"))
        assertTrue(quiet.contains("Turn off Favorites only"))
    }

    // The finder, on a database.

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()

    @After
    fun tearDown() = db.close()

    private suspend fun playlist(): Pair<Long, Long> =
        db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u")) to
            db.epg().insertSource(EpgSourceEntity(url = "e", name = "E", origin = EpgOrigin.MANUAL))

    /** A big playlist fills the database's row limit before the favourite's show: it still comes, and the cap after it. */
    @Test
    fun aFavouriteFarDownABigPlaylistStillShows() = runBlocking {
        val (pid, src) = playlist()
        val busy = (1..30).map { channel("Busy $it", it, pid, "$src:b$it") }
        db.channels().insertAll(busy + channel("Fav", 999, pid, "$src:fav") + channel("Hidden Fav", 1000, pid, "$src:hid", hidden = true))
        db.epg().insertProgrammes(
            busy.mapIndexed { i, c -> ProgrammeEntity(sourceId = src, epgRef = c.epgRef!!, startMs = at + (i + 1) * 60_000L, stopMs = at + hour, title = "Busy show ${i + 1}", generation = 0) } +
                ProgrammeEntity(sourceId = src, epgRef = "$src:fav", startMs = at + 90 * 60_000L, stopMs = at + 2 * hour, title = "Fav show", generation = 0) +
                ProgrammeEntity(sourceId = src, epgRef = "$src:hid", startMs = at + 95 * 60_000L, stopMs = at + 2 * hour, title = "Hidden show", generation = 0),
        )
        val finder = RadarFinder(db, clock = { at }, limit = 10)
        // Without favourites: the row limit stops before the favourite's show, as before.
        val before = finder.find(pid)
        assertFalse(before.of(null).soon.any { it.programme.title == "Fav show" })
        db.favorites().toggle(pid, "Fav", nowMs = 1)
        db.favorites().toggle(pid, "Hidden Fav", nowMs = 2)
        val found = finder.find(pid)
        assertEquals(listOf("Fav show"), found.of(null, favoritesOnly = true).soon.map { it.programme.title })
        // Off, Radar is exactly as it was without the switch: the second query's shows stay out of the list and the counts.
        assertEquals(titles(before.of(null)), titles(found.of(null)))
        assertEquals(before.count(null), found.count(null))
        assertEquals(before.count(ProgrammeKind.MOVIES), found.count(ProgrammeKind.MOVIES))
    }

    @Test
    fun aPlaylistWithoutFavouritesFindsAsBefore() = runBlocking {
        val (pid, src) = playlist()
        db.channels().insertAll(listOf(channel("A", 1, pid, "$src:a")))
        db.epg().insertProgrammes(listOf(ProgrammeEntity(sourceId = src, epgRef = "$src:a", startMs = at - 60_000L, stopMs = at + hour, title = "On A", generation = 0)))
        val found = RadarFinder(db, clock = { at }).find(pid)
        assertFalse(found.hasFavorites)
        assertEquals(listOf("On A") to emptyList<String>(), titles(found.of(null)))
        assertEquals(0, found.count(null, favoritesOnly = true))
    }
}
