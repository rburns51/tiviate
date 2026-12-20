package app.tiviate

import app.tiviate.player.PlaybackIssue
import app.tiviate.player.PlaybackState
import app.tiviate.ui.player.frameRateLabel
import app.tiviate.ui.player.hasQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV: the picture quality box ("720p · 30 fps") of the guide's preview and of full screen. */
class QualityBadgeTest {
    @Test fun `the frame rate reads as the info bar writes it`() {
        assertEquals("30 fps", frameRateLabel(30f))
        assertEquals("60 fps", frameRateLabel(59.94f))
        assertEquals("24 fps", frameRateLabel(23.976f))
        assertEquals("50 fps", frameRateLabel(50f))
    }

    @Test fun `no frame rate until it is known`() {
        assertNull(frameRateLabel(null))
        assertNull(frameRateLabel(0f))
    }

    @Test fun `quality shows only for a picture with nothing wrong`() {
        assertTrue(PlaybackState(videoHeight = 720).hasQuality())
        assertFalse(PlaybackState().hasQuality())
        assertFalse(PlaybackState(videoHeight = 720, error = "x").hasQuality())
        assertFalse(PlaybackState(videoHeight = 720, issue = PlaybackIssue.values().first()).hasQuality())
    }
}
