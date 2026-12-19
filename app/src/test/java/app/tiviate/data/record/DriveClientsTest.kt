package app.tiviate.data.record

import app.tiviate.data.AppSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.rules.TemporaryFolder

/** Which Google client a recordings sign-in uses, the settings' defaults, and the upload book's file. Made-up values only. */
@RunWith(AndroidJUnit4::class)
class DriveClientsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val builtIn = DriveClient("built-in-test-only", "built-in-secret-test-only", builtIn = true)
    private val withSyncKey = AppSettings(syncDriveClientId = "own-test-only", syncDriveClientSecret = "own-secret-test-only")

    @Test
    fun offUntilTheViewerSignsInAndKeepsTheBoxCopyByDefaultOff() {
        val s = AppSettings()
        assertFalse(s.recDrive)
        assertNull(s.recDriveRefresh)
        assertFalse("the box keeps only what is still uploading", s.recDriveKeepLocal)
        assertFalse(DriveRecordings.signedIn(s))
    }

    @Test
    fun theBuildsOwnClientComesFirstThenTheViewersOwnSyncKey() {
        assertEquals(builtIn, DriveRecordings.clientForSignIn(withSyncKey, builtIn))
        assertEquals(DriveClient("own-test-only", "own-secret-test-only", false), DriveRecordings.clientForSignIn(withSyncKey, null))
        assertNull("neither: nothing to sign in with", DriveRecordings.clientForSignIn(AppSettings(), null))
        assertNull("a key without its secret is no key", DriveRecordings.clientForSignIn(AppSettings(syncDriveClientId = "x"), null))
    }

    @Test
    fun aSignInKeepsTheClientItWasGivenTo() {
        val onBuiltIn = withSyncKey.copy(recDriveRefresh = "r", recDriveClient = builtIn.id)
        assertEquals(builtIn, DriveRecordings.clientOfSignIn(onBuiltIn, builtIn))
        val onOwn = withSyncKey.copy(recDriveRefresh = "r", recDriveClient = "own-test-only")
        assertEquals("own-test-only", DriveRecordings.clientOfSignIn(onOwn, builtIn)?.id)
        // The Sync key was changed (or the build's client is another one now): the sign-in has no client, so it says to sign in again.
        assertNull(DriveRecordings.clientOfSignIn(onOwn.copy(syncDriveClientId = "changed"), builtIn))
        assertNull(DriveRecordings.clientOfSignIn(onBuiltIn, null))
    }

    @Test
    fun theRecordingsSignInStaysOnThisDevice() {
        // "sync_" keys are never in a backup or a synced setup.
        listOf("sync_rec_drive", "sync_rec_drive_refresh", "sync_rec_drive_client", "sync_rec_drive_keep_local").forEach {
            assertTrue(it, app.tiviate.data.SettingsStore.deviceOnly(it))
        }
    }

    @Test
    fun onlyDriveAddressesCountAsInDrive() {
        assertTrue(DriveRecordings.remote("https://www.googleapis.com/drive/v3/files/abc?alt=media"))
        assertTrue(DriveRecordings.inDrive("https://www.googleapis.com/drive/v3/files/abc?alt=media"))
        assertFalse(DriveRecordings.remote("/storage/emulated/0/Movies/News.ts"))
        assertFalse(DriveRecordings.inDrive("https://example.com/drive/v3/files/abc?alt=media"))
        assertFalse(DriveRecordings.inDrive(null))
    }

    @Test
    fun theBookComesBackFromItsFileAndSurvivesABrokenOne() {
        val f = File(tmp.root, "drive-uploads.json")
        val book = DriveUploadBook(f)
        book.update(3) { DriveUpload(DriveUpload.WAITING, reason = "Google Drive could not be reached.", fileKey = "k", session = "https://s/1", sent = 10, total = 20) }
        book.update(4) { DriveUpload(DriveUpload.MOVED, url = "https://www.googleapis.com/drive/v3/files/x?alt=media") }
        assertEquals(book.all.value, DriveUploadBook(f).all.value)
        book.remove(3)
        assertEquals(setOf(4L), DriveUploadBook(f).all.value.keys)
        // Progress between confirmations is shown but not written.
        book.update(4, save = false) { it?.copy(sent = 5) }
        assertEquals(0L, DriveUploadBook(f).get(4)?.sent)
        f.writeText("{\"4\": {\"state\": \"mo") // cut off by a kill mid-write
        assertTrue(DriveUploadBook(f).all.value.isEmpty())
    }
}
