package app.tiviate.ui.player

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.SettingsStore
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Sedate TV: the multi-view layout picked is remembered, and the older switches follow it for builds that only know them. */
@RunWith(AndroidJUnit4::class)
class MultiViewLayoutSettingTest {

    @Test
    fun thePickedLayoutIsSaved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-mv-${System.nanoTime()}.preferences_pb"))
        store.update { MultiViewLayouts.choose(it, MultiViewLayouts.PIP_TWO) }
        // Read back from the stored preferences, not from the copy in memory.
        assertEquals(MultiViewLayouts.PIP_TWO, MultiViewLayouts.of(store.settings.first()))
        store.update { it.copy(multiViewLayout = null) }
        assertEquals("cleared: the older switches decide again", MultiViewLayouts.GRID, MultiViewLayouts.of(store.settings.first()))
    }

    @Test
    fun aNewInstallStartsWithFourEqualPictures() {
        assertEquals(MultiViewLayouts.GRID, MultiViewLayouts.of(AppSettings()))
    }

    @Test
    fun theOlderSwitchesFollowThePick() {
        val big = MultiViewLayouts.choose(AppSettings(), MultiViewLayouts.BIG_THREE_RIGHT)
        assertTrue(big.multiViewBig); assertFalse(big.multiViewTwo)
        val two = MultiViewLayouts.choose(big, MultiViewLayouts.TWO)
        assertTrue(two.multiViewTwo); assertFalse(two.multiViewBig)
        val pip = MultiViewLayouts.choose(two, MultiViewLayouts.PIP_THREE)
        assertFalse(pip.multiViewTwo); assertFalse(pip.multiViewBig)
        assertEquals("pip_three", pip.multiViewLayout)
    }
}
