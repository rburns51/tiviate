package app.tiviate.ui.player

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Sedate TV (#41): a multi-view tile that failed tries again by itself three times, after 4, 8 and 16 seconds, then
 * stops and shows a refresh icon. OK on the tile tries again at once and allows three more tries.
 */
class TileRetryTest {
    private val network = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
    private val decoder = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED

    @Test
    fun threeTriesAfterFourEightAndSixteenSecondsThenItStops() {
        val retry = TileRetry()
        assertEquals(listOf(4_000L, 8_000L, 16_000L, null), List(4) { retry.failed(network, 0L) })
        assertTrue(retry.gaveUp)
        assertNull("no more tries by itself", retry.failed(network, 0L))
    }

    @Test
    fun okTriesAgainAtOnceWithThreeMoreTries() {
        val retry = TileRetry()
        repeat(4) { retry.failed(network, 0L) }
        assertTrue(retry.gaveUp)
        assertTrue("OK on a tile that stopped tries now", retry.retryNow())
        assertFalse(retry.gaveUp)
        // The try just made is the first of three: two more, after 4 and 8 seconds.
        assertEquals(listOf(4_000L, 8_000L, null), List(3) { retry.failed(network, 0L) })
        assertTrue(retry.gaveUp)
        assertTrue("and again", retry.retryNow())
    }

    @Test
    fun okWhileTriesAreLeftChangesNothing() {
        val retry = TileRetry()
        retry.failed(network, 0L)
        assertFalse(retry.retryNow())
        assertEquals(8_000L, retry.failed(network, 0L))
    }

    @Test
    fun aPictureThatLastsStartsTheTriesOver() {
        val retry = TileRetry()
        repeat(3) { retry.failed(network, 0L) }
        retry.playing(100_000L)
        assertEquals("ten seconds of picture: a new failure starts over", 4_000L, retry.failed(network, 110_000L))
    }

    @Test
    fun aPictureForAMomentDoesNotStartThemOver() {
        // A provider that sends a second of video and then drops the line would otherwise cycle for ever.
        val retry = TileRetry()
        repeat(2) { retry.failed(network, 0L) }
        retry.playing(50_000L)
        assertEquals(16_000L, retry.failed(network, 52_000L))
        retry.playing(70_000L)
        assertNull(retry.failed(network, 71_000L))
        assertTrue(retry.gaveUp)
    }

    @Test
    fun aDeviceShortOfDecodersFollowsTheSameRule() {
        val retry = TileRetry()
        assertEquals(listOf(4_000L, 8_000L, 16_000L, null), List(4) { retry.failed(decoder, 0L) })
    }

    @Test
    fun errorsNoRetryCanFixStopAtOnce() {
        val retry = TileRetry()
        assertNull(retry.failed(PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED, 0L))
        assertTrue(retry.gaveUp)
        assertNull(TileRetry().failed(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED, 0L))
        // A provider's "limit reached" page instead of video reads as an unsupported container: worth another try.
        assertEquals(4_000L, TileRetry().failed(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, 0L))
    }

    @Test
    fun aFreshStartAfterTheAppWasHidden() {
        val retry = TileRetry()
        repeat(4) { retry.failed(network, 0L) }
        retry.reset()
        assertFalse(retry.gaveUp)
        assertEquals(4_000L, retry.failed(network, 0L))
    }
}
