package app.tiviate

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.ui.I18n
import app.tiviate.ui.t
import app.tiviate.ui.tfs
import app.tiviate.ui.ts
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV round 8: Robert's second copy review. A reviewed change reaches only the place the review names; the same
 * English elsewhere (a KEEP row) reads as before.
 */
@RunWith(AndroidJUnit4::class) // org.json needs Robolectric
class CopyReviewRound8Test {

    @Before
    fun load() = I18n.useTable("en", SedateText.parse(File("src/sedate/assets/${SedateText.ASSET}").readText(), "en"))

    @After
    fun reset() = I18n.useTable("en", emptyMap())

    @Test
    fun aReviewedPlaceChangesAndTheSameTextElsewhereStays() {
        assertEquals("Press Back again to exit Sedate TV", ts("Press Back again to exit", "guide_exit"))
        assertEquals("Press Back again to exit", t("Press Back again to exit"))
        assertEquals("Clear viewing history", ts("Clear history", "settings_recent"))
        assertEquals("Clear history", t("Clear history"))
        assertEquals("Remote Buttons", ts("Remote buttons", "settings_row"))
        assertEquals("Remote buttons", t("Remote buttons"))
        assertEquals("Enter or paste the API key", ts("Paste or type the key", "api_key_service"))
        assertEquals("Enter or paste API key", t("Paste or type the key"))
        assertEquals("Connect the other device to the same Wi-Fi network and open Sync.", ts("Open Settings → Sync on the other device too, on the same Wi-Fi.", "sync_code"))
        assertEquals("On the other device, connect to the same Wi-Fi network and open Sync.", t("Open Settings → Sync on the other device too, on the same Wi-Fi."))
    }

    @Test
    fun categoryTilesFollowTheirOwnRows() {
        assertEquals("TV guide sources", ts("TV guide sources", "section_tile_guide"))
        assertEquals("TV Guide Sources", t("TV guide sources"))
        assertEquals("Sync between devices", ts("Sync between devices", "section_tile_sync"))
        assertEquals("Sync Between Devices", ts("Sync between devices", "section_list"))
        assertEquals("Sync Between Devices", t("Sync between devices"))
    }

    @Test
    fun placeholdersStillFill() {
        assertEquals("Done (3 selected)", tfs("Done (%d chosen)", "kids_groups", 3))
        assertEquals("Could not verify the key: timeout", tfs("Couldn't check: %s", "api_key_service", "timeout"))
        assertEquals("No results for “abc”", tfs("Nothing found for “%s”", "phone_channels", "abc"))
        assertEquals("Auto-close delay for channel list and options", t("Close the channel list and options after"))
    }
}
