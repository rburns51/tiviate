package app.tiviate.data.update

import app.tiviate.data.update.AutoUpdatePolicy.HOUR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Install updates automatically": when to check, download, install and wait. Pure code, no Android. */
class AutoUpdatePolicyTest {
    private val now = 1_800_000_000_000L

    /** A box with the setting on, idle, on Ethernet, Android 14, a verified 0.9.7.2 waiting for a day. */
    private fun state(
        enabled: Boolean = true,
        sdk: Int = 34,
        mayInstallApps: Boolean = true,
        lastCheckAt: Long = now - 13 * HOUR,
        failures: Int = 0,
        lastFailureAt: Long = 0,
        readyVersion: String? = "0.9.7.2",
        readySince: Long = now - 24 * HOUR,
        currentVersion: String = "0.9.7.1",
        skipped: String? = null,
        declinedAt: Long = 0,
        quietRefused: Boolean = false,
        appVisible: Boolean = false,
        backgroundPlaying: Boolean = false,
        recordingRunning: Boolean = false,
        nextRecordingAt: Long? = null,
        unmetered: Boolean = true,
        canReopen: Boolean = false,
    ) = AutoUpdateState(
        enabled = enabled, sdk = sdk, mayInstallApps = mayInstallApps, nowMs = now, lastCheckAt = lastCheckAt,
        failures = failures, lastFailureAt = lastFailureAt, readyVersion = readyVersion, readySince = readySince,
        currentVersion = currentVersion, skipped = skipped, declinedAt = declinedAt, quietRefused = quietRefused,
        appVisible = appVisible, backgroundPlaying = backgroundPlaying, recordingRunning = recordingRunning,
        nextRecordingAt = nextRecordingAt, unmetered = unmetered, canReopen = canReopen,
    )

    // --- When to check

    @Test
    fun checksTwiceADayOnAnUnmeteredNetwork() {
        assertTrue(AutoUpdatePolicy.shouldCheck(state(lastCheckAt = now - 12 * HOUR)))
        assertFalse("checked an hour ago", AutoUpdatePolicy.shouldCheck(state(lastCheckAt = now - HOUR)))
        assertTrue("WorkManager ran the 12-hour job a little early", AutoUpdatePolicy.shouldCheck(state(lastCheckAt = now - 11 * HOUR)))
        assertTrue("never checked", AutoUpdatePolicy.shouldCheck(state(lastCheckAt = 0)))
        assertFalse("mobile data or a metered hotspot", AutoUpdatePolicy.shouldCheck(state(unmetered = false)))
        assertFalse("setting off", AutoUpdatePolicy.shouldCheck(state(enabled = false)))
    }

    @Test
    fun aClockSetBackDoesNotStopTheChecks() {
        assertTrue("last check is in the future", AutoUpdatePolicy.shouldCheck(state(lastCheckAt = now + 5 * 24 * HOUR)))
    }

    @Test
    fun aFailureWaitsLongerEachTimeUpToADay() {
        assertEquals(0L, AutoUpdatePolicy.retryDelay(0))
        assertEquals(HOUR / 2, AutoUpdatePolicy.retryDelay(1))
        assertEquals(HOUR, AutoUpdatePolicy.retryDelay(2))
        assertEquals(2 * HOUR, AutoUpdatePolicy.retryDelay(3))
        assertEquals(16 * HOUR, AutoUpdatePolicy.retryDelay(6))
        assertEquals(24 * HOUR, AutoUpdatePolicy.retryDelay(7))
        assertEquals("no overflow after many failures", 24 * HOUR, AutoUpdatePolicy.retryDelay(500))
    }

    @Test
    fun noCheckBeforeTheBackoffEnds() {
        // Three failures: wait two hours from the last one.
        assertFalse(AutoUpdatePolicy.shouldCheck(state(lastCheckAt = 0, failures = 3, lastFailureAt = now - HOUR)))
        assertTrue(AutoUpdatePolicy.shouldCheck(state(lastCheckAt = 0, failures = 3, lastFailureAt = now - 2 * HOUR)))
        assertEquals(now + HOUR, AutoUpdatePolicy.nextTryAt(failures = 3, lastFailureAt = now - HOUR))
        // The retry 30 minutes after a failed check checks again, although the last check was only 30 minutes ago.
        assertTrue(AutoUpdatePolicy.shouldCheck(state(lastCheckAt = now - 31 * 60_000L, failures = 1, lastFailureAt = now - 31 * 60_000L)))
        assertEquals(0L, AutoUpdatePolicy.nextTryAt(failures = 0, lastFailureAt = now))
    }

    // --- What to download

    @Test
    fun downloadsOnlyANewerReleaseNotYetDownloaded() {
        assertTrue(AutoUpdatePolicy.shouldDownload("0.9.7.2", "0.9.7.1", skipped = null, testBuilds = false, readyVersion = null))
        assertFalse("already waiting", AutoUpdatePolicy.shouldDownload("0.9.7.2", "0.9.7.1", null, false, readyVersion = "0.9.7.2"))
        assertTrue("a newer one replaces it", AutoUpdatePolicy.shouldDownload("0.9.7.3", "0.9.7.1", null, false, readyVersion = "0.9.7.2"))
        assertFalse("same version", AutoUpdatePolicy.shouldDownload("0.9.7.1", "0.9.7.1", null, false, null))
        assertFalse("older", AutoUpdatePolicy.shouldDownload("0.9.7.0", "0.9.7.1", null, false, null))
        assertFalse("the viewer chose Later for it", AutoUpdatePolicy.shouldDownload("0.9.7.2", "0.9.7.1", skipped = "0.9.7.2", testBuilds = false, readyVersion = null))
        assertFalse("test build without Test builds", AutoUpdatePolicy.shouldDownload("0.9.7.2-test.1", "0.9.7.1", null, false, null))
        assertTrue(AutoUpdatePolicy.shouldDownload("0.9.7.2-test.1", "0.9.7.1", null, testBuilds = true, readyVersion = null))
        assertFalse("its APK failed the checks before", AutoUpdatePolicy.shouldDownload("0.9.7.2", "0.9.7.1", null, false, null, rejected = "0.9.7.2"))
        assertTrue("a later release is tried", AutoUpdatePolicy.shouldDownload("0.9.7.3", "0.9.7.1", null, false, null, rejected = "0.9.7.2"))
    }

    // --- Installing in the background (Android 12 and newer)

    @Test
    fun installsQuietlyWhenTheAppIsOutOfSight() {
        assertEquals(InstallWay.QUIET, AutoUpdatePolicy.whenIdle(state()))
        assertEquals(InstallWay.QUIET, AutoUpdatePolicy.whenIdle(state(sdk = 31)))
    }

    @Test
    fun neverWhileOnScreenPlayingOrRecording() {
        assertEquals("on screen (guide, menus or a channel)", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(appVisible = true)))
        assertEquals("sound playing in the background", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(backgroundPlaying = true)))
        assertEquals("a recording or download running", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(recordingRunning = true)))
    }

    @Test
    fun notWhenARecordingStartsSoon() {
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(nextRecordingAt = now + 29 * 60_000L)))
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(nextRecordingAt = now - 60_000L)))
        assertEquals(InstallWay.QUIET, AutoUpdatePolicy.whenIdle(state(nextRecordingAt = now + 31 * 60_000L)))
    }

    @Test
    fun androidElevenAndOlderCannotInstallInTheBackground() {
        // Before Android 12 every install by an ordinary app needs the viewer to confirm, and the confirmation can only
        // be shown while the app is on screen: the background never installs there.
        for (sdk in 24..30) assertEquals("sdk $sdk", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(sdk = sdk)))
    }

    @Test
    fun aTvThatRefusedTheQuietInstallIsNotAskedQuietlyAgain() {
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(quietRefused = true)))
    }

    @Test
    fun nothingToInstall() {
        assertEquals("nothing downloaded", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(readyVersion = null)))
        assertEquals("setting off", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(enabled = false)))
        assertEquals("no permission to install apps", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(mayInstallApps = false)))
        assertEquals("already installed", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(readyVersion = "0.9.7.1")))
        assertEquals("Later for that version", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(skipped = "0.9.7.2")))
        assertEquals("inside the backoff", InstallWay.NONE, AutoUpdatePolicy.whenIdle(state(failures = 2, lastFailureAt = now - 10 * 60_000L)))
    }

    // --- Installing when the app starts

    @Test
    fun beforeAndroidTwelveTheStartAsksOnce() {
        assertEquals(InstallWay.CONFIRM, AutoUpdatePolicy.atStart(state(sdk = 25, appVisible = true), openingChannel = false))
        assertEquals(InstallWay.CONFIRM, AutoUpdatePolicy.atStart(state(sdk = 30, appVisible = true), openingChannel = false))
        assertEquals("a quiet install the TV refused", InstallWay.CONFIRM, AutoUpdatePolicy.atStart(state(sdk = 34, quietRefused = true), openingChannel = false))
    }

    @Test
    fun cancelledConfirmationWaitsThreeDays() {
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.atStart(state(sdk = 28, declinedAt = now - 2 * 24 * HOUR), openingChannel = false))
        assertEquals(InstallWay.CONFIRM, AutoUpdatePolicy.atStart(state(sdk = 28, declinedAt = now - 3 * 24 * HOUR), openingChannel = false))
    }

    @Test
    fun androidTwelveAndNewerInstallsAtStartOnlyWhenItCanReopenOrWaitedLong() {
        // Quietly at start closes the app; without "Display over other apps" (Android 10+) it can't open itself again.
        assertEquals(InstallWay.QUIET, AutoUpdatePolicy.atStart(state(canReopen = true), openingChannel = false))
        assertEquals("prefers the next idle moment", InstallWay.NONE, AutoUpdatePolicy.atStart(state(canReopen = false), openingChannel = false))
        assertEquals("never idle for three days", InstallWay.QUIET,
            AutoUpdatePolicy.atStart(state(canReopen = false, readySince = now - 3 * 24 * HOUR), openingChannel = false))
    }

    @Test
    fun aChannelPickedOnTheHomeScreenIsNotHeldUp() {
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.atStart(state(sdk = 28), openingChannel = true))
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.atStart(state(canReopen = true), openingChannel = true))
    }

    @Test
    fun theStartWaitsForARecording() {
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.atStart(state(sdk = 28, recordingRunning = true), openingChannel = false))
        assertEquals(InstallWay.NONE, AutoUpdatePolicy.atStart(state(canReopen = true, nextRecordingAt = now + 10 * 60_000L), openingChannel = false))
    }

    @Test
    fun defaultIsOnOnlyInSedateBuilds() {
        assertTrue(app.tiviate.data.defaultAutoInstallUpdates(sedate = true))
        assertFalse(app.tiviate.data.defaultAutoInstallUpdates(sedate = false))
    }
}
