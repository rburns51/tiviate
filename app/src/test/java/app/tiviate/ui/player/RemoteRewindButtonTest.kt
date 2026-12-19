package app.tiviate.ui.player

import android.view.KeyEvent
import app.tiviate.data.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: "Rewind live TV on or off" can be given to a remote button. */
class RemoteRewindButtonTest {
    @Test
    fun itIsAnActionAButtonCanBeGivenAndItIsKept() {
        assertEquals("Rewind live TV on or off", RemoteButtons.label(RemoteButtons.LIVE_REWIND))
        val stored = RemoteButtons.encode(mapOf(KeyEvent.KEYCODE_PROG_YELLOW to RemoteButtons.LIVE_REWIND))
        assertEquals(mapOf(KeyEvent.KEYCODE_PROG_YELLOW to RemoteButtons.LIVE_REWIND), RemoteButtons.decode(stored))
    }

    @Test
    fun eachPressTurnsItTheOtherWay() {
        val on = RemoteButtons.toggleLiveRewind(AppSettings(liveRewind = false))
        assertTrue(on.liveRewind)
        assertFalse(RemoteButtons.toggleLiveRewind(on).liveRewind)
    }
}
