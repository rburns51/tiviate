package app.tiviate.player

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSystemClock

/**
 * The real timer counts time since boot, not the date: a box that sets its date after start-up (or a
 * daylight-saving or network time correction) must neither fire it at once nor hold it off.
 * Robolectric moves the uptime clock only when told to, and leaves the wall clock alone.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SleepTimerClockTest {

    @Test
    fun followsTheTimeSinceBootNotTheDate() {
        val timer = SleepTimer()
        timer.start(30)
        assertEquals(30, timer.minutesLeft())
        ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
        assertTrue("due after 30 minutes of uptime", timer.isDue())
    }
}
