package app.tiviate.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate live-speed (item 5): "Match TV refresh rate to video" is a three-way choice, off by default, kept on each box. */
@RunWith(AndroidJUnit4::class)
class RefreshRateMatchSettingTest {
    @Test
    fun itIsOffByDefaultAndKeepsTheChoice() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-afr-${System.nanoTime()}.preferences_pb"))
        assertEquals(RefreshRateMatch.OFF, store.settings.first().refreshRateMatch)
        store.update { it.copy(refreshRateMatch = RefreshRateMatch.SEAMLESS) }
        assertEquals(RefreshRateMatch.SEAMLESS, store.settings.first().refreshRateMatch)
        store.update { it.copy(refreshRateMatch = RefreshRateMatch.ALWAYS) }
        assertEquals(RefreshRateMatch.ALWAYS, store.settings.first().refreshRateMatch)
    }

    @Test
    fun itStaysOnEachBox() {
        assertEquals("s", SettingsStore.keyTypes["refresh_rate_match"])
        assertFalse(SettingsStore.shared("refresh_rate_match"))
        assertTrue(SettingsStore.syncLocal("refresh_rate_match"))
        assertEquals("OFF", SettingsStore.defaultsRaw()["refresh_rate_match"])
    }
}
