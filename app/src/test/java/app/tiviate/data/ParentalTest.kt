package app.tiviate.data

import app.tiviate.data.db.ChannelEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalTest {
    private fun channel(key: String, group: String?) = ChannelEntity(
        playlistId = 3, stableKey = key, number = 1, name = key, groupName = group, logoUrl = null, streamUrl = "http://x/$key",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
        catchupDays = null, sortIndex = 1, syncStamp = 1,
    )

    /** A grown-up profile can ask for the PIN; leaving a kids profile does whenever a PIN is set. */
    @Test
    fun aLockedProfileAsksForThePinToSwitchToIt() {
        val me = app.tiviate.data.db.ProfileEntity(id = 1, name = "Me")
        val dad = app.tiviate.data.db.ProfileEntity(id = 2, name = "Dad")
        val kid = app.tiviate.data.db.ProfileEntity(id = 3, name = "Kid", kids = true)
        val s = AppSettings(pinHash = Parental.hash("1234"), lockedProfiles = setOf("2"))
        assertTrue(Profiles.needsPin(s, active = me, target = dad))
        assertFalse(Profiles.needsPin(s, active = dad, target = me))
        assertFalse("already watching", Profiles.needsPin(s, active = dad, target = dad))
        assertTrue("leaving a kids profile", Profiles.needsPin(s, active = kid, target = me))
        assertFalse("no PIN set: nothing to ask", Profiles.needsPin(s.copy(pinHash = null), active = me, target = dad))
    }

    /** "Forgot PIN?" removes the PIN: a PIN pad then could never open, so leaving the kids profile asks nothing. */
    @Test
    fun withNoPinTheKidsProfileCanBeLeft() {
        val me = app.tiviate.data.db.ProfileEntity(id = 1, name = "Me")
        val dad = app.tiviate.data.db.ProfileEntity(id = 2, name = "Dad")
        val kid = app.tiviate.data.db.ProfileEntity(id = 3, name = "Kid", kids = true)
        val noPin = AppSettings(pinHash = null, lockedProfiles = setOf("2"))
        assertFalse("no PIN: nothing could open the pad", Profiles.needsPin(noPin, active = kid, target = me))
        assertFalse("a locked grown-up profile without a PIN", Profiles.needsPin(noPin, active = kid, target = dad))
        val withPin = noPin.copy(pinHash = Parental.hash("1234"))
        assertTrue("with a PIN, leaving still asks", Profiles.needsPin(withPin, active = kid, target = me))
        assertTrue("with a PIN, to another kids profile too", Profiles.needsPin(withPin, active = kid, target = kid.copy(id = 4)))
    }

    /** Reddit (WillingObscurity): a locked Movies & Series group locks its titles, apart from a TV group of the same name. */
    @Test
    fun aLockedLibraryGroupLocksItsTitlesOnly() {
        val key = Parental.libraryGroupKey(3, series = false, "Kids")
        val s = AppSettings(pinHash = Parental.hash("1234"), lockedGroups = setOf(key))
        assertTrue(Parental.libraryLocked(s, 3, series = false, "Kids"))
        assertFalse("the series' group of that name", Parental.libraryLocked(s, 3, series = true, "Kids"))
        assertFalse("another playlist's", Parental.libraryLocked(s, 4, series = false, "Kids"))
        assertFalse("the TV group of that name", Parental.locked(s, channel("a", "Kids")))
        assertFalse("no PIN, no lock", Parental.libraryLocked(s.copy(pinHash = null), 3, series = false, "Kids"))
        assertTrue("films without a group lock as one", Parental.libraryLocked(s.copy(lockedGroups = setOf(Parental.libraryGroupKey(3, false, null))), 3, false, null))
    }

    @Test
    fun thePinIsStoredAsAHashOnly() {
        val hash = Parental.hash("1234")
        assertEquals(64, hash.length)
        assertNotEquals("1234", hash)
        assertEquals("the same PIN always gives the same hash", hash, Parental.hash("1234"))
        val s = AppSettings(pinHash = hash)
        assertTrue(Parental.matches(s, "1234"))
        assertFalse(Parental.matches(s, "4321"))
        assertFalse("no PIN set: nothing matches", Parental.matches(AppSettings(), "1234"))
    }

    @Test
    fun aChannelIsLockedByItselfOrByItsGroup() {
        val kids = channel("k1", "Kids")
        val news = channel("n1", "News")
        val s = AppSettings(pinHash = Parental.hash("1234"), lockedChannels = setOf("3:n1"), lockedGroups = setOf("3|Kids"))
        assertTrue(Parental.locked(s, kids))
        assertTrue(Parental.locked(s, news))
        assertFalse(Parental.locked(s, channel("m1", "Movies")))
        assertFalse("the same group name in another playlist", Parental.locked(s, kids.copy(playlistId = 4)))
        assertFalse("no PIN: locks don't apply", Parental.locked(s.copy(pinHash = null), kids))
    }

    @Test
    fun fiveWrongPinsPauseThePadForAMinute() {
        var now = 0L
        val guard = PinGuard(clock = { now })
        repeat(4) { guard.onResult(false) }
        assertEquals(0L, guard.waitMs())
        guard.onResult(true) // a right PIN starts the count again
        repeat(4) { guard.onResult(false) }
        assertEquals(0L, guard.waitMs())
        guard.onResult(false)
        assertEquals(PinGuard.PAUSE_MS, guard.waitMs())
        now += 45_000
        assertEquals(15_000L, guard.waitMs())
        now += 15_000
        assertEquals(0L, guard.waitMs())
    }

    /** imd-tv idea (0.7.4): the recovery word opens a forgotten PIN; its case and spaces don't matter. */
    @Test
    fun theRecoveryWordOpensAForgottenPin() {
        val s = AppSettings(pinHash = Parental.hash("2468"), pinRecoveryHash = Parental.recoveryHash("Sunflower"))
        org.junit.Assert.assertTrue(Parental.recovers(s, "  sunflower "))
        org.junit.Assert.assertFalse(Parental.recovers(s, "sunflowers"))
        org.junit.Assert.assertFalse("none set, none works", Parental.recovers(AppSettings(pinHash = Parental.hash("2468")), "sunflower"))
    }
}
