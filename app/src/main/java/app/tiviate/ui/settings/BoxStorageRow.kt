package app.tiviate.ui.settings

import androidx.compose.runtime.Composable
import app.tiviate.ui.t
import app.tiviate.ui.tf

/**
 * Sedate TV (ui-fix), Settings → Recording: this box's storage, under "Where recordings are kept". Kept on this box, it
 * is where they stay; with Google Drive, where they are made until Google Drive has them. OK moves to the next storage
 * ([index] of [count]: the built-in storage, then any USB drive or memory card).
 */
@Composable
internal fun BoxStorageRow(driveChosen: Boolean, index: Int, count: Int, free: String, onNext: (Int) -> Unit) {
    ValueRow(
        if (driveChosen) t("Working space on this box") else t("Storage on this box"),
        (if (index == 0) t("This device") else t("USB drive or memory card")) + "  ·  " + tf("%s free", free),
        "setting_recording_folder",
        caption = when {
            driveChosen -> t("Recordings are made here first and stay here until Google Drive has all of them.")
            count == 1 -> t("Plug in a USB drive to record onto it.")
            else -> null
        },
    ) {
        if (count > 1) onNext((index + 1) % count)
    }
}
