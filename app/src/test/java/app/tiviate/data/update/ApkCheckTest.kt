package app.tiviate.data.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** A downloaded update is installed only when it is this app, signed by the same key, and newer. */
class ApkCheckTest {
    private val key = setOf("69cb2d80")
    private val installed = ApkFacts("us.sedation.tv", versionCode = 5801, versionName = "0.9.7.1", signers = key)
    private val good = ApkFacts("us.sedation.tv", versionCode = 5802, versionName = "0.9.7.2", signers = key)

    @Test
    fun theNextReleaseSignedByTheSameKeyPasses() {
        assertEquals(ApkVerdict.OK, ApkCheck.verdict(installed, good, expectedVersion = "0.9.7.2"))
        assertEquals("a leading v on the tag", ApkVerdict.OK, ApkCheck.verdict(installed, good, expectedVersion = "v0.9.7.2"))
    }

    @Test
    fun anotherKeyIsRefused() {
        assertEquals(ApkVerdict.OTHER_SIGNER, ApkCheck.verdict(installed, good.copy(signers = setOf("deadbeef")), "0.9.7.2"))
        assertEquals("an extra signer", ApkVerdict.OTHER_SIGNER, ApkCheck.verdict(installed, good.copy(signers = key + "deadbeef"), "0.9.7.2"))
    }

    @Test
    fun unreadableOrUnsignedIsRefused() {
        assertEquals(ApkVerdict.UNREADABLE, ApkCheck.verdict(installed, null, "0.9.7.2"))
        assertEquals(ApkVerdict.UNREADABLE, ApkCheck.verdict(installed, good.copy(signers = emptySet()), "0.9.7.2"))
        assertEquals("own signature unknown", ApkVerdict.UNREADABLE, ApkCheck.verdict(installed.copy(signers = emptySet()), good, "0.9.7.2"))
    }

    @Test
    fun anotherAppIsRefused() {
        assertEquals(ApkVerdict.OTHER_APP, ApkCheck.verdict(installed, good.copy(packageName = "app.tiviate"), "0.9.7.2"))
        assertEquals(ApkVerdict.OTHER_APP, ApkCheck.verdict(installed, good.copy(packageName = null), "0.9.7.2"))
    }

    @Test
    fun theSameOrAnOlderBuildIsRefused() {
        assertEquals(ApkVerdict.NOT_NEWER, ApkCheck.verdict(installed, good.copy(versionCode = 5801), "0.9.7.2"))
        assertEquals(ApkVerdict.NOT_NEWER, ApkCheck.verdict(installed, good.copy(versionCode = 5700), "0.9.7.2"))
    }

    @Test
    fun anApkThatIsNotTheReleaseItCameWithIsRefused() {
        // The tag said 0.9.7.3 but the APK is 0.9.7.2: installing it would offer 0.9.7.3 again forever.
        assertEquals(ApkVerdict.WRONG_VERSION, ApkCheck.verdict(installed, good, expectedVersion = "0.9.7.3"))
        assertEquals(ApkVerdict.WRONG_VERSION, ApkCheck.verdict(installed, good.copy(versionName = null), "0.9.7.2"))
    }
}
