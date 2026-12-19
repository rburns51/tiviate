package app.tiviate.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * Sedate TV (gradle -Psedate) updates from rburns51/tiviate. Its versions are upstream's x.y.z plus a fourth number,
 * Sedate's own release (x.y.z.N, tagged vx.y.z.N; test builds vx.y.z.N-test.M as GitHub pre-releases).
 */
@RunWith(AndroidJUnit4::class) // org.json needs Robolectric
class SedateUpdatesTest {
    @Test
    fun sedateAsksRobertsForkAndTiviateItsOwn() {
        assertEquals("rburns51/tiviate", UpdateChecker.repo(sedate = true))
        assertEquals("Amitk2108/tiviate", UpdateChecker.repo(sedate = false))
    }

    @Test
    fun theBuildAsksItsOwnRepository() {
        val own = if (app.tiviate.BuildConfig.SEDATE) "rburns51/tiviate" else "Amitk2108/tiviate"
        assertEquals("https://api.github.com/repos/$own/releases/latest", UpdateChecker.LATEST_URL)
    }

    @Test
    fun aSedateReleaseIsOfferedOverTheOneBefore() {
        assertTrue("a test build (.0) gets the first release", UpdateChecker.shouldOffer("0.9.7.1", "0.9.7.0", skipped = null))
        assertTrue(UpdateChecker.shouldOffer("0.9.7.2", "0.9.7.1", skipped = null))
        assertTrue("after an upstream merge", UpdateChecker.shouldOffer("0.9.8.1", "0.9.7.3", skipped = null))
        assertFalse(UpdateChecker.shouldOffer("0.9.7.1", "0.9.7.1", skipped = null))
        assertFalse("x.y.z.0 is the same version as x.y.z", UpdateChecker.isNewer("0.9.7", "0.9.7.0"))
    }

    @Test
    fun sedateTestBuildsOnlyOnTheTestChannel() {
        assertFalse(UpdateChecker.shouldOffer("0.9.7.2-test.1", "0.9.7.1", skipped = null))
        assertTrue(UpdateChecker.shouldOffer("0.9.7.2-test.1", "0.9.7.1", skipped = null, testBuilds = true))
        assertTrue("the release beats its test builds", UpdateChecker.isNewer("0.9.7.2", "0.9.7.2-test.1"))
    }

    /** The fork's unrelated pre-release, tagged minimalist-preview-1, is never offered. */
    @Test
    fun theMinimalistPreviewIsNeverOffered() {
        val preview = """{"tag_name":"minimalist-preview-1","draft":false,"prerelease":true,"body":"",
            "assets":[{"name":"tiviate-minimalist-preview-1.apk","browser_download_url":"https://x/p.apk","size":5}]}"""
        assertNull("not a release", UpdateChecker.parseLatest(preview))
        assertEquals("the JSON itself reads", "minimalist-preview-1", UpdateChecker.parseNewest("[$preview]", testBuilds = true)!!.version)
        assertFalse(UpdateChecker.shouldOffer("minimalist-preview-1", "0.9.7.0", skipped = null, testBuilds = true))
        // GitHub lists the newest first: a Sedate release published after the preview is the one the test channel finds.
        val list = """[
            {"tag_name":"v0.9.7.1","draft":false,"prerelease":false,"body":"","assets":[{"name":"SedateTV-0.9.7.1.apk","browser_download_url":"https://x/s.apk","size":6}]},
            $preview
        ]"""
        assertEquals("0.9.7.1", UpdateChecker.parseNewest(list, testBuilds = true)!!.version)
        assertTrue(UpdateChecker.shouldOffer("0.9.7.1", "0.9.7.0", skipped = null, testBuilds = true))
    }
}
