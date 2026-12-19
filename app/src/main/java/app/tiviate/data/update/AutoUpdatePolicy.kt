package app.tiviate.data.update

/** How a downloaded update is put in place. */
enum class InstallWay {
    /** Not now. */
    NONE,

    /** Android 12+: a PackageInstaller session the system completes without asking (the app updating itself). */
    QUIET,

    /** Android's own confirmation, shown while the app is on screen: the only way before Android 12. */
    CONFIRM,
}

/** Everything [AutoUpdatePolicy] decides from, read by [AutoUpdater] on the device. */
data class AutoUpdateState(
    /** "Install updates automatically" and "Check for updates automatically" both on, in a build that updates itself. */
    val enabled: Boolean,
    val sdk: Int,
    /** "Install unknown apps" granted to this app (always true before Android 8, where the system asks per install). */
    val mayInstallApps: Boolean,
    val nowMs: Long,
    val lastCheckAt: Long,
    /** Failed checks, downloads or installs in a row; reset by a success. */
    val failures: Int,
    val lastFailureAt: Long,
    /** A downloaded and verified update waiting to be installed. */
    val readyVersion: String?,
    val readySince: Long,
    val currentVersion: String,
    /** The version the viewer chose "Later" for in the update dialog. */
    val skipped: String?,
    /** When the viewer last cancelled Android's install confirmation. */
    val declinedAt: Long,
    /** Android answered a quiet install with "needs confirmation": this TV is treated like Android 11 from then on. */
    val quietRefused: Boolean,
    /** Some screen of the app is visible (including picture-in-picture). */
    val appVisible: Boolean,
    /** "Keep playing in the background" is playing. */
    val backgroundPlaying: Boolean,
    /** A recording or a download is running. */
    val recordingRunning: Boolean,
    /** When the next scheduled recording starts, its early padding included; null when none is scheduled. */
    val nextRecordingAt: Long?,
    val unmetered: Boolean,
    /** After a quiet install the new version can open itself (Android 9 and older, or "Display over other apps"). */
    val canReopen: Boolean,
)

/**
 * When the quiet updater checks, downloads and installs. Pure code (tested in AutoUpdatePolicyTest); [AutoUpdater] reads
 * the device into an [AutoUpdateState] and does what this says.
 *
 * The rules: check twice a day on an unmetered network; download only a newer release the viewer did not put off;
 * install only when nothing plays or records and no recording starts within half an hour. Android 12+ installs in the
 * background while the app is out of sight; older Android can install only with the viewer's OK, so it asks when the
 * app starts, before a channel plays. A failure waits 30 minutes, then twice as long each time, up to a day.
 */
object AutoUpdatePolicy {
    const val HOUR = 3_600_000L
    const val CHECK_EVERY_MS = 12 * HOUR
    /** A check is due a little before [CHECK_EVERY_MS]: WorkManager may run a periodic job early. */
    const val CHECK_DUE_MS = 11 * HOUR
    const val FIRST_RETRY_MS = HOUR / 2
    const val MAX_RETRY_MS = 24 * HOUR
    const val RECORDING_MARGIN_MS = 30 * 60_000L
    /** A cancelled confirmation is not shown again for this long. */
    const val ASK_AGAIN_MS = 3 * 24 * HOUR
    /** Android 12+: an update that found no idle moment for this long is installed at the next start anyway. */
    const val WAIT_FOR_IDLE_MS = 3 * 24 * HOUR
    /** Android 12 (API 31): PackageInstaller.SessionParams.setRequireUserAction. */
    const val QUIET_MIN_SDK = 31

    /** How long to wait after the [failures]th failure in a row: 30 min, 1 h, 2 h, ... up to 24 h. */
    fun retryDelay(failures: Int): Long {
        if (failures <= 0) return 0
        val doublings = (failures - 1).coerceAtMost(10)
        return (FIRST_RETRY_MS shl doublings).coerceAtMost(MAX_RETRY_MS)
    }

    /** The earliest time anything is tried again; 0 when nothing failed. */
    fun nextTryAt(failures: Int, lastFailureAt: Long): Long = if (failures <= 0) 0 else lastFailureAt + retryDelay(failures)

    private fun backedOff(s: AutoUpdateState): Boolean = s.nowMs < nextTryAt(s.failures, s.lastFailureAt)

    fun shouldCheck(s: AutoUpdateState): Boolean {
        if (!s.enabled || !s.unmetered || backedOff(s)) return false
        // A retry after a failure goes ahead once the backoff ended, however recent the failed check was.
        if (s.failures > 0) return true
        // A clock set back (a TV without network time) would otherwise wait until it catches up.
        return s.lastCheckAt > s.nowMs || s.nowMs - s.lastCheckAt >= CHECK_DUE_MS
    }

    /**
     * A release found by a check: download it unless it is not newer, put off ("Later"), already waiting, or [rejected]
     * (its APK failed the checks once: downloading it again every day would only waste data).
     */
    fun shouldDownload(remote: String, current: String, skipped: String?, testBuilds: Boolean, readyVersion: String?, rejected: String? = null): Boolean =
        UpdateChecker.shouldOffer(remote, current, skipped, testBuilds) && remote.removePrefix("v") != readyVersion?.removePrefix("v") &&
            remote.removePrefix("v") != rejected?.removePrefix("v")

    /** Playing in the background, recording, or a recording about to start (or already due). */
    fun busy(s: AutoUpdateState): Boolean =
        s.backgroundPlaying || s.recordingRunning || (s.nextRecordingAt != null && s.nextRecordingAt - s.nowMs < RECORDING_MARGIN_MS)

    private fun installable(s: AutoUpdateState): Boolean {
        val ready = s.readyVersion ?: return false
        return s.enabled && s.mayInstallApps && !busy(s) && !backedOff(s) &&
            UpdateChecker.isNewer(ready, s.currentVersion, testBuilds = true) &&
            ready.removePrefix("v") != s.skipped?.removePrefix("v")
    }

    private fun quietPossible(s: AutoUpdateState): Boolean = s.sdk >= QUIET_MIN_SDK && !s.quietRefused

    /** In the background (the app out of sight): only a quiet install, so only Android 12+. */
    fun whenIdle(s: AutoUpdateState): InstallWay =
        if (installable(s) && !s.appVisible && quietPossible(s)) InstallWay.QUIET else InstallWay.NONE

    /**
     * As the app starts, before a channel plays. [openingChannel]: started from a channel on the TV's home screen, which
     * the viewer wants now. Android 12+ prefers the next idle moment, unless the new version can reopen itself or the
     * update has waited three days; older Android asks, and after a Cancel waits three days before asking again.
     */
    fun atStart(s: AutoUpdateState, openingChannel: Boolean): InstallWay {
        if (openingChannel || !installable(s)) return InstallWay.NONE
        return if (quietPossible(s)) {
            if (s.canReopen || s.nowMs - s.readySince >= WAIT_FOR_IDLE_MS) InstallWay.QUIET else InstallWay.NONE
        } else {
            if (s.nowMs - s.declinedAt >= ASK_AGAIN_MS) InstallWay.CONFIRM else InstallWay.NONE
        }
    }
}

/** What the updater knows about an APK (the installed app or a download). [signers]: SHA-256 of each signing certificate. */
data class ApkFacts(val packageName: String?, val versionCode: Long, val versionName: String?, val signers: Set<String>)

enum class ApkVerdict { OK, UNREADABLE, OTHER_APP, OTHER_SIGNER, NOT_NEWER, WRONG_VERSION }

/** Whether a downloaded APK may replace the installed app. Android checks the signature again when installing. */
object ApkCheck {
    fun verdict(installed: ApkFacts, apk: ApkFacts?, expectedVersion: String): ApkVerdict = when {
        apk == null || apk.signers.isEmpty() || installed.signers.isEmpty() -> ApkVerdict.UNREADABLE
        apk.packageName == null || apk.packageName != installed.packageName -> ApkVerdict.OTHER_APP
        apk.signers != installed.signers -> ApkVerdict.OTHER_SIGNER
        apk.versionCode <= installed.versionCode -> ApkVerdict.NOT_NEWER
        apk.versionName?.removePrefix("v") != expectedVersion.removePrefix("v") -> ApkVerdict.WRONG_VERSION
        else -> ApkVerdict.OK
    }
}
