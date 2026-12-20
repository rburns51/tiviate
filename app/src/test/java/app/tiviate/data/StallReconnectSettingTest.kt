package app.tiviate.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate reddit-fixes (report A): "Reconnect a stalled channel after" is Automatic by default and kept on each box. */
@RunWith(AndroidJUnit4::class)
class StallReconnectSettingTest {
    @Test
    fun itIsAutomaticByDefaultAndKeepsTheChoice() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-stall-${System.nanoTime()}.preferences_pb"))
        assertEquals(StallReconnectWait.AUTOMATIC, store.settings.first().stallReconnect)
        for (choice in StallReconnectWait.entries) {
            store.update { it.copy(stallReconnect = choice) }
            assertEquals(choice, store.settings.first().stallReconnect)
        }
    }

    @Test
    fun itStaysOnEachBox() {
        assertEquals("s", SettingsStore.keyTypes["stall_reconnect"])
        assertFalse(SettingsStore.shared("stall_reconnect"))
        assertTrue(SettingsStore.syncLocal("stall_reconnect"))
        assertEquals("AUTOMATIC", SettingsStore.defaultsRaw()["stall_reconnect"])
    }

    @Test
    fun theChoicesAreFiveToThirtySecondsBetweenAutomaticAndOff() {
        assertEquals(listOf(null, 5, 10, 15, 20, 30, null), StallReconnectWait.entries.map { it.seconds })
        assertEquals(StallReconnectWait.AUTOMATIC, StallReconnectWait.entries.first())
        assertEquals(StallReconnectWait.OFF, StallReconnectWait.entries.last())
        assertEquals(10_000L, StallReconnectWait.S10.waitMs)
        assertNull(StallReconnectWait.OFF.waitMs)
        assertEquals(StallReconnectWait.AUTOMATIC, StallReconnectWait.fromStored(null))
        assertEquals(StallReconnectWait.AUTOMATIC, StallReconnectWait.fromStored("S45"))
        assertEquals(StallReconnectWait.S15, StallReconnectWait.fromStored("S15"))
    }
}
