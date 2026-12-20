package app.tiviate.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (ui-fix): "Save recordings to" goes through this device, any USB drive, then Google Drive, and round again. */
class SaveToTest {
    @Test
    fun withNoUsbDriveItIsThisDeviceOrGoogleDrive() {
        assertEquals(SaveTo.Drive, saveToNext(driveChosen = false, index = 0, folders = 1))
        assertEquals(SaveTo.Folder(0), saveToNext(driveChosen = true, index = 0, folders = 1))
    }

    @Test
    fun aUsbDriveComesBetween() {
        assertEquals(SaveTo.Folder(1), saveToNext(false, 0, 2))
        assertEquals(SaveTo.Drive, saveToNext(false, 1, 2))
        assertEquals(SaveTo.Folder(0), saveToNext(true, 1, 2))
    }
}
