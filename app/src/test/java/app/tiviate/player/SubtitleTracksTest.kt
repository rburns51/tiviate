package app.tiviate.player

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import java.io.File
import java.nio.file.Files
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode

/**
 * Sedate box-fixes (P1): a stream that carries DVB subtitles, teletext and a data PID (the older Drive recordings, many
 * live channels) plays. Round 4: the recording reader (TS only) handed raw DVB subtitle samples to a text renderer that no
 * longer decodes them the old way, and every start failed. The fixture is made by resources/subtitles/make_dvbsub_ts.py.
 */
@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SubtitleTracksTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val stream = File("src/test/resources/subtitles/dvbsub.ts").readBytes()
    private val root = Files.createTempDirectory("subs").toFile()
    private val engines = ArrayList<Media3Engine>()
    private var server: MockWebServer? = null

    @After
    fun tearDown() {
        engines.forEach { it.release() }
        server?.shutdown()
        root.deleteRecursively()
    }

    init { app.tiviate.data.EventLog.init(context) }

    private fun engine(settings: AppSettings = AppSettings()) = Media3Engine(context, OkHttpClient(), settings).also { engines += it }

    /** Waits until [done], failing at once if the player reports an error or the engine gives up. */
    private fun playsUntil(engine: Media3Engine, what: String, timeoutMs: Long = 20_000, done: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            val error: PlaybackException? = engine.player.playerError
            assertNull("no error while waiting for $what: ${error?.errorCodeName} ${error?.cause}", error)
            assertNull("no issue while waiting for $what", engine.state.value.issue)
            assertEquals("no retry while waiting for $what: ${describe(engine)}", 0, engine.state.value.retrying)
            assertTrue("waited for $what: ${describe(engine)}", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun describe(e: Media3Engine) = "state ${e.player.playbackState} at ${e.player.currentPosition} ms, tracks " +
        e.player.currentTracks.groups.joinToString { g -> (0 until g.length).joinToString { "${g.getTrackFormat(it).sampleMimeType}${if (g.isTrackSelected(it)) "*" else ""}" } } +
        "; log: " + app.tiviate.data.EventLog.text().takeLast(1_200)

    private fun textSelected(engine: Media3Engine): Format? =
        engine.player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
            .flatMap { g -> (0 until g.length).filter(g::isTrackSelected).map(g::getTrackFormat) }
            .firstOrNull { it.sampleMimeType != MimeTypes.APPLICATION_CEA608 }

    /** Subtitles on for all channels (English): the DVB subtitle track is chosen at once, whatever the sound. */
    private val subtitlesOn = AppSettings(subtitlesForAll = true, preferredTextLanguage = "en")

    /** Chosen, ready, and still without an error [holdMs] later (the text renderer reads the first subtitle at the start). */
    // [ready]: false where Robolectric (no video or sound decoders, a stopped clock) never reaches READY even without
    // subtitles' help: the Rewind buffer's live list, and a file whose only playable track is the subtitles. The check is
    // then that the subtitles are chosen and nothing fails while the text renderer reads them.
    private fun playsWithSubtitles(e: Media3Engine, what: String, holdMs: Long = 2_000, ready: Boolean = true) {
        playsUntil(e, "$what: the DVB subtitles chosen") { textSelected(e) != null && (!ready || e.player.playbackState == androidx.media3.common.Player.STATE_READY) }
        val until = System.currentTimeMillis() + holdMs
        playsUntil(e, "$what: still playing") { System.currentTimeMillis() > until }
    }

    @Test
    fun theFixtureCarriesADvbSubtitleTrack() {
        val e = engine()
        val file = File(root, "old (1).ts").apply { writeBytes(stream) }
        e.play(file.toURI().toString(), emptyMap(), "ua", "vod:recording:1")
        playsUntil(e, "tracks") {
            e.player.currentTracks.groups.any { g ->
                g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.getTrackFormat(it).language == "en" && g.getTrackFormat(it).sampleMimeType != MimeTypes.APPLICATION_CEA608 }
            }
        }
    }

    /** The older Drive recordings: no index, read by the TS reader alone. The subtitles reach the renderer as cues. */
    @Test
    fun aRecordingWithoutAnIndexPlaysWithItsDvbSubtitlesOn() {
        val e = engine(subtitlesOn)
        val file = File(root, "old (3).ts").apply { writeBytes(stream) }
        e.play(file.toURI().toString(), emptyMap(), "ua", "vod:recording:3")
        playsWithSubtitles(e, "recording", ready = false)
        assertEquals("read into cues while reading the file", MimeTypes.APPLICATION_MEDIA3_CUES, textSelected(e)!!.sampleMimeType)
    }

    /** A live channel with DVB subtitles and teletext, plain and through the Rewind buffer. */
    @Test
    fun aLiveChannelWithDvbSubtitlesPlaysPlainAndThroughRewind() {
        val s = MockWebServer().also { server = it }
        s.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // A live stream that does not end while the test looks (the fixture over and over, sent slowly).
                val body = Buffer()
                repeat(30) { body.write(stream) }
                return MockResponse().setBody(body).setHeader("Content-Type", "video/mp2t").throttleBody(64_000, 250, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        }
        s.start()
        for (rewind in listOf(false, true)) {
            val e = engine(subtitlesOn.copy(liveRewind = rewind))
            e.play(s.url("/live/$rewind.ts").toString(), emptyMap(), "ua", "live-$rewind")
            playsWithSubtitles(e, "live, rewind $rewind", ready = !rewind)
            if (rewind) assertEquals("through the Rewind buffer's own list", "file", e.player.currentMediaItem?.localConfiguration?.uri?.scheme)
            e.stop()
        }
    }

    /** Whatever a subtitle track does, it never stops the picture and sound: a text failure is recognised as one. */
    @Test
    fun aFailingTextTrackIsToldApartFromOtherFailures() {
        val legacy = ExoPlaybackException.createForUnexpected(
            RuntimeException(IllegalStateException("Legacy decoding is disabled, can't handle application/dvbsubs samples (expected application/x-media3-cues).")),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )
        assertTrue(SubtitleSafety.textTrackFailed(legacy))
        val renderer = ExoPlaybackException.createForRenderer(
            IllegalStateException("bad cue"), "TextRenderer", 2, Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_DVBSUBS).build(),
            C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        assertTrue(SubtitleSafety.textTrackFailed(renderer))
        val video = ExoPlaybackException.createForRenderer(
            IllegalStateException("codec"), "MediaCodecVideoRenderer", 0, Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build(),
            C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED,
        )
        assertFalse(SubtitleSafety.textTrackFailed(video))
        assertFalse(SubtitleSafety.textTrackFailed(PlaybackException("net", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
    }

    /** A recording never starts under the last live picture; a reconnect keeps its own; another channel keeps it a moment. */
    @Test
    fun theOldPictureGoesAtOnceForARecording() {
        assertEquals(StaleFrame.Action.BLACK_NOW, StaleFrame.decide("live:1629", "vod:recording:4"))
        assertEquals(StaleFrame.Action.BLACK_NOW, StaleFrame.decide("vod:recording:4", "live:1629"))
        assertEquals(StaleFrame.Action.BLACK_LATER, StaleFrame.decide("live:1629", "live:1628"))
        assertEquals(StaleFrame.Action.KEEP, StaleFrame.decide("live:1629", "live:1629"))
        assertEquals(StaleFrame.Action.KEEP, StaleFrame.decide(null, "vod:recording:4"))
    }
}
