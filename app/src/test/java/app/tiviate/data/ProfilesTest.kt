package app.tiviate.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Household profiles (Tevium idea, 0.7.4): each one's own favourites, recents and teams; a kids profile's groups only. */
@RunWith(AndroidJUnit4::class)
class ProfilesTest {

    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()
    private val store = SettingsStore.forFile(
        File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "settings-profiles-${System.nanoTime()}.preferences_pb"),
    )
    private val profiles = Profiles(db, store)

    @After
    fun tearDown() = db.close()

    private suspend fun seed(): Long {
        val pid = db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "u"))
        db.channels().insertAll(
            listOf("News One" to "News", "Toon Time" to "Kids", "Sport Two" to "Sports", "Puppet Show" to "Kids").mapIndexed { i, (n, g) ->
                ChannelEntity(
                    playlistId = pid, stableKey = n, number = i + 1, name = n, groupName = g, logoUrl = null, streamUrl = "s$i",
                    tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
                    catchupDays = null, sortIndex = i + 1, syncStamp = 1,
                )
            },
        )
        return pid
    }

    private suspend fun favorites(pid: Long) = db.favorites().observeKeys(pid).first().sorted()
    private suspend fun all(pid: Long) = db.channels().listRaw(ChannelQuery.select(pid, Category.All, ChannelSort.PLAYLIST)).map { it.name }

    @Test
    fun eachProfileKeepsItsOwnFavoritesRecentsAndTeams() = runBlocking {
        val pid = seed()
        db.favorites().toggle(pid, "News One", nowMs = 1)
        db.history().record(pid, "Sport Two", nowMs = 2, watchedSec = 60)
        store.update { it.copy(sportsTeams = setOf("soccer/eng.1\u001F359\u001FArsenal")) }

        val me = profiles.enable("Me")
        assertEquals("what was there becomes the first profile's", listOf("News One"), favorites(pid))
        val sam = profiles.add("Sam", kids = false, allowed = emptySet())
        profiles.switchTo(sam)
        assertEquals(emptyList<String>(), favorites(pid))
        assertNull(db.history().entry(pid, "Sport Two"))
        assertEquals(emptySet<String>(), store.settings.first().sportsTeams)
        db.favorites().toggle(pid, "Toon Time", nowMs = 3)

        profiles.switchTo(me)
        assertEquals(listOf("News One"), favorites(pid))
        assertEquals(2L, db.history().entry(pid, "Sport Two")?.lastWatchedAt)
        assertEquals(setOf("soccer/eng.1\u001F359\u001FArsenal"), store.settings.first().sportsTeams)
        profiles.switchTo(sam)
        assertEquals(listOf("Toon Time"), favorites(pid))
        assertEquals(sam, store.settings.first().activeProfileId)
    }

    @Test
    fun aKidsProfileShowsOnlyItsGroups() = runBlocking {
        val pid = seed()
        val me = profiles.enable("Me")
        val kid = profiles.add("Kid", kids = true, allowed = setOf(Profiles.groupKey(pid, "Kids")))
        profiles.switchTo(kid)
        assertEquals(listOf("Toon Time", "Puppet Show"), all(pid))
        assertEquals(listOf("Kids"), db.channels().categories(pid).first().map { it.name })
        assertNull("a number outside its groups tunes nothing", db.channels().byNumber(pid, 1))
        db.favorites().toggle(pid, "News One", nowMs = 1) // even a favourite from elsewhere stays out
        assertEquals(emptyList<String>(), db.channels().listRaw(ChannelQuery.select(pid, Category.Favorites, ChannelSort.PLAYLIST)).map { it.name })

        profiles.switchTo(me)
        assertEquals(listOf("News One", "Toon Time", "Sport Two", "Puppet Show"), all(pid))
    }

    /** Settings lost (a damaged file starts from the defaults) while a kid watched: profiles are off, so no kids limits stay. */
    @Test
    fun withProfilesOffAtStartNoKidsLimitsStay() = runBlocking {
        val pid = seed()
        profiles.enable("Me")
        profiles.switchTo(profiles.add("Kid", kids = true, allowed = setOf(Profiles.groupKey(pid, "Kids"))))
        profiles.dropKidsLimitsWhenOff() // profiles on with the kid watching: the limits are theirs and stay
        assertEquals(listOf("Toon Time", "Puppet Show"), all(pid))

        val damaged = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "settings-damaged-${System.nanoTime()}.preferences_pb")
        damaged.writeBytes(byteArrayOf(0x0A, 0x7F, 0x01, 0x02, 0x03))
        val fresh = Profiles(db, SettingsStore.forFile(damaged))
        assertEquals(false, fresh.kidsOn.first())
        fresh.dropKidsLimitsWhenOff()
        assertEquals(listOf("News One", "Toon Time", "Sport Two", "Puppet Show"), all(pid))
    }
}
