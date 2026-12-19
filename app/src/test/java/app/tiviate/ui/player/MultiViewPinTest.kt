package app.tiviate.ui.player

import app.tiviate.data.AppSettings
import app.tiviate.data.Parental
import app.tiviate.data.db.ChannelEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Multi-view: a tile's channel asks for the PIN exactly when the main player would. */
class MultiViewPinTest {
    private fun channel(key: String, group: String?) = ChannelEntity(
        playlistId = 3, stableKey = key, number = 1, name = key, groupName = group, logoUrl = null, streamUrl = "http://x/$key",
        tvgId = null, tvgName = null, userAgent = null, referrer = null, epgRef = null, logoFallback = null,
        catchupDays = null, sortIndex = 1, syncStamp = 1,
    )

    private val sports = channel("sports", "Sports")
    private val news = channel("news", "News")
    private val pin = AppSettings(pinHash = Parental.hash("2468"))

    @Test
    fun aLockedChannelAsksUntilThePinWasEntered() {
        val s = pin.copy(lockedChannels = setOf(Parental.channelKey(sports)))
        assertTrue(multiViewNeedsPin(s, unlocked = false, sports))
        assertFalse("after the PIN", multiViewNeedsPin(s, unlocked = true, sports))
        assertFalse("another channel", multiViewNeedsPin(s, unlocked = false, news))
    }

    @Test
    fun aLockedGroupLocksItsChannels() {
        val s = pin.copy(lockedGroups = setOf(Parental.groupKey(3, "Sports")))
        assertTrue(multiViewNeedsPin(s, unlocked = false, sports))
        assertFalse(multiViewNeedsPin(s, unlocked = false, news))
        assertFalse("the same group name in another playlist", multiViewNeedsPin(s, unlocked = false, sports.copy(playlistId = 4)))
    }

    @Test
    fun withoutAPinOrALockNothingAsks() {
        assertFalse("a PIN, nothing locked", multiViewNeedsPin(pin, unlocked = false, sports))
        val noPin = AppSettings(lockedChannels = setOf(Parental.channelKey(sports)))
        assertFalse("locked, but no PIN set (forgotten and removed)", multiViewNeedsPin(noPin, unlocked = false, sports))
    }
}
