package app.tiviate.diag

import app.tiviate.diag.PlaybackRecord.Ended
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate playback-diag: what one start counts while it plays. */
class PlaybackSessionTest {
    private val buffering = PlaybackSession.STATE_BUFFERING
    private val ready = PlaybackSession.STATE_READY
    private fun session() = PlaybackSession(PlaybackRecord(atMs = 1, kind = PlaybackRecord.Kind.LIVE, channel = "News One"), startedAt = 1_000)

    private fun PlaybackSession.picture(at: Long) { state(ready, at); firstPicture(at, 3_000); isPlaying(true, at) }

    @Test
    fun startTimesAreFromTheStart() {
        val s = session()
        s.state(buffering, 1_000)
        s.bytes(1_000, 1_300)
        s.picture(2_200)
        s.firstSound(2_250)
        val r = s.finish(12_200, Ended.STOPPED, null)
        assertEquals(300L, r.firstDataMs)
        assertEquals(1_200L, r.firstPictureMs)
        assertEquals(1_250L, r.firstSoundMs)
        assertEquals(3_000L, r.bufferedAtPictureMs)
        assertEquals("the first load is not a pause", 0, r.rebuffers)
        assertEquals(10_000L, r.playedMs)
        assertEquals(11_200L, r.totalMs)
    }

    @Test
    fun loadingWhilePlayingIsCountedWithItsTime() {
        val s = session()
        s.picture(2_000)
        s.state(buffering, 5_000); s.state(ready, 7_000)
        s.state(buffering, 9_000)
        val r = s.finish(10_000, Ended.CHANNEL_CHANGED, null)
        assertEquals(2, r.rebuffers)
        assertEquals("an open pause counts up to the end", 3_000L, r.rebufferMs)
    }

    @Test
    fun aPausedPlayerIsNotAStall() {
        val s = session()
        s.picture(2_000)
        s.playWhenReady(false, 3_000); s.isPlaying(false, 3_000)
        s.state(buffering, 4_000)
        s.state(ready, 60_000)
        s.playWhenReady(true, 60_000); s.isPlaying(true, 60_000)
        val r = s.finish(70_000, Ended.STOPPED, null)
        assertEquals(0, r.rebuffers)
        assertEquals(0L, r.rebufferMs)
        assertEquals("paused time is not played time", 11_000L, r.playedMs)
    }

    @Test
    fun pausingDuringALoadEndsThatPause() {
        val s = session()
        s.picture(2_000)
        s.state(buffering, 5_000)
        s.playWhenReady(false, 6_000)
        assertEquals(1_000L, s.finish(30_000, Ended.STOPPED, null).rebufferMs)
    }

    @Test
    fun loadingAfterTheViewerMovesInTheStreamIsNotAPause() {
        val s = session()
        s.picture(2_000)
        s.seek(5_000)
        s.state(buffering, 5_000); s.state(ready, 8_000)
        s.state(buffering, 9_000); s.state(ready, 9_500)
        val r = s.finish(10_000, Ended.STOPPED, null)
        assertEquals("only the load after it played again", 1, r.rebuffers)
        assertEquals(500L, r.rebufferMs)
    }

    @Test
    fun finishingDoesNotChangeTheSession() {
        val s = session()
        s.picture(2_000)
        s.state(buffering, 5_000)
        s.finish(6_000, Ended.APP_CLOSED, null)
        s.state(ready, 7_000)
        val r = s.finish(8_000, Ended.STOPPED, null)
        assertEquals(1, r.rebuffers)
        assertEquals(2_000L, r.rebufferMs)
        assertEquals(6_000L, r.playedMs)
    }

    @Test
    fun aChannelChangeAfterTheEngineGaveUpIsAnError() {
        val s = session()
        s.reconnect("no data or connection lost"); s.reconnect("no data or connection lost"); s.reconnect("account busy")
        s.gaveUp("Can't play this channel")
        val r = s.finish(20_000, Ended.CHANNEL_CHANGED, null)
        assertEquals(Ended.ERROR, r.ended)
        assertEquals(3, r.reconnects)
        assertEquals("no data or connection lost, account busy", r.reconnectReasons)
        assertEquals("Can't play this channel", r.errorText)
        assertNull(r.firstPictureMs)
    }

    @Test
    fun theBitrateIsMeasuredOnlyOverFiveSecondsAndADeclaredOneWins() {
        val s = session()
        s.bytes(500_000, 2_000)
        s.bytes(500_000, 6_000)
        assertNull(s.finish(4_000, Ended.STOPPED, null).bitrateKbps)
        val r = s.finish(12_000, Ended.STOPPED, null)
        assertEquals(800, r.bitrateKbps) // 8,000,000 bits over 10 s
        assertTrue(r.bitrateMeasured)
        s.video("H.264", 1920, 1080, 50f, 6_000_000, "MPEG-TS")
        val d = s.finish(12_000, Ended.STOPPED, null)
        assertEquals(6_000, d.bitrateKbps)
        assertFalse(d.bitrateMeasured)
        assertEquals(50f, d.frameRate)
    }

    @Test
    fun theDecoderAndWhyAreKept() {
        val s = session()
        s.decoder("c2.android.avc.decoder", false, DecoderReason.FALLBACK)
        val r = s.finish(5_000, Ended.STOPPED, EngineFacts(tunnelling = true, frameRateMatch = "START", rewind = true, frameRate = 25f))
        assertEquals("c2.android.avc.decoder", r.decoder)
        assertEquals(false, r.hardware)
        assertEquals(DecoderReason.FALLBACK, r.decoderReason)
        assertTrue(r.fellBack)
        assertTrue(r.tunnelling && r.rewind)
        assertEquals(25f, r.frameRate)
    }

    @Test
    fun codecNamesAreShortAndPlain() {
        assertEquals("H.264", Codecs.video("video/avc", null))
        assertEquals("H.265", Codecs.video("video/hevc", null))
        assertEquals("AAC stereo", Codecs.audio("audio/mp4a-latm", 2))
        assertEquals("Dolby Digital 5.1", Codecs.audio("audio/ac3", 6))
        assertEquals(false, DecoderNames.isHardware("OMX.google.h264.decoder"))
        assertEquals(true, DecoderNames.isHardware("OMX.amlogic.avc.decoder.awesome2"))
        assertEquals(true, DecoderNames.isHardware("c2.amlogic.avc.decoder"))
        assertEquals(false, DecoderNames.isHardware("c2.android.hevc.decoder"))
    }
}
