package app.tiviate.player

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.AppSettings
import app.tiviate.data.BufferPreset
import app.tiviate.data.sync.HttpClients
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.LooperMode

@RunWith(AndroidJUnit4::class)
@LooperMode(LooperMode.Mode.PAUSED)
class Media3EngineTest {

    /** TOX3 reports ("no sound on some HD channels"): a report now says which tracks a channel has and which one plays. */
    @Test
    fun theTracksNoteSaysWhatIsChosenAndWhatTheDeviceCantPlay() {
        fun group(f: androidx.media3.common.Format, supported: Boolean, selected: Boolean) = androidx.media3.common.Tracks.Group(
            androidx.media3.common.TrackGroup(f), false,
            intArrayOf(if (supported) androidx.media3.common.C.FORMAT_HANDLED else androidx.media3.common.C.FORMAT_UNSUPPORTED_SUBTYPE), booleanArrayOf(selected),
        )
        fun format(mime: String) = androidx.media3.common.Format.Builder().setSampleMimeType(mime)
        val video = group(format(androidx.media3.common.MimeTypes.VIDEO_H265).setWidth(1920).setHeight(1080).build(), supported = true, selected = true)
        val lithuanian = group(format(androidx.media3.common.MimeTypes.AUDIO_AAC).setChannelCount(2).setLanguage("lt").build(), supported = true, selected = true)
        val english = group(format(androidx.media3.common.MimeTypes.AUDIO_AC3).setChannelCount(6).setLanguage("en").build(), supported = false, selected = false)
        assertEquals(
            "video HEVC 1920×1080 *; audio AAC Stereo lt *, Dolby Digital 5.1 en (can't play)",
            describeTracks(androidx.media3.common.Tracks(listOf(video, lithuanian, english))),
        )
        assertEquals("a silent channel says so", "video HEVC 1920×1080 *; audio none", describeTracks(androidx.media3.common.Tracks(listOf(video))))
    }

    @Test
    fun englishChannelsGetSubtitlesHindiChannelsDoNot() {
        assertTrue(autoSubtitles(audioLanguage = "en", enabled = true, forAll = false))
        assertTrue(autoSubtitles(audioLanguage = "eng", enabled = true, forAll = false))
        assertFalse(autoSubtitles(audioLanguage = "hi", enabled = true, forAll = false))
        assertFalse("unknown language: leave them off", autoSubtitles(audioLanguage = null, enabled = true, forAll = false))
        assertFalse("setting off", autoSubtitles(audioLanguage = "en", enabled = false, forAll = false))
        assertFalse("subtitles for all channels already decide", autoSubtitles(audioLanguage = "en", enabled = true, forAll = true))
        assertEquals(1, pickSubtitle(listOf("hi", "en", null)))
        assertEquals(2, pickSubtitle(listOf("hi", "ta", null)))
        assertEquals(null, pickSubtitle(listOf("hi", "ta")))
    }

    @Test
    fun audioSyncShiftsTheClockButNeverBelowZero() {
        assertEquals(1_250_000L, shiftAudioClock(1_000_000L, 250_000L))
        assertEquals(750_000L, shiftAudioClock(1_000_000L, -250_000L))
        assertEquals(0L, shiftAudioClock(100_000L, -500_000L))
        val unknown = androidx.media3.exoplayer.audio.AudioSink.CURRENT_POSITION_NOT_SET
        assertEquals(unknown, shiftAudioClock(unknown, 250_000L))
    }

    /** Crash report #132 (0.8.3): an rtsp:// channel crashed Tiviate; a link of a kind it can't play shows the error card. */
    @Test
    fun aLinkOfAKindTiviateCantPlayShowsTheErrorInsteadOfCrashing() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("https://cdn.example/live.ism/Manifest", emptyMap(), "Tiviate", "ss") // Smooth Streaming: no player part
        assertEquals(PlaybackIssue.UNSUPPORTED_FORMAT, engine.state.value.issue)
        assertFalse(engine.state.value.isBuffering)
        engine.release()
    }

    /** Report #132: rtsp:// channels (cameras, some providers) play. */
    @Test
    fun anRtspLinkGetsAPlayer() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("rtsp://camera.example/live", emptyMap(), "Tiviate", "cam")
        assertNull(engine.state.value.issue)
        assertTrue("it is starting", engine.state.value.isBuffering)
        engine.release()
    }

    /**
     * Reddit (Google TV Streamer, Android 14 QMS): the video asked the TV for its frame rate on every channel. Sedate
     * live-speed: Media3 never asks by itself now; RefreshRateMatcher asks after the channel settles, as the setting says.
     */
    @Test
    fun theFrameRateIsOnlyAskedForWithMatchRefreshRateOn() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        engine.reconfigure(AppSettings(matchRefreshRate = true))
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        engine.reconfigure(AppSettings(matchRefreshRate = false))
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, engine.player.videoChangeFrameRateStrategy)
        engine.release()
    }

    @Test
    fun constructsWithIdleStateAndRebuildsOnSettingsChange() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertFalse(engine.state.value.isPlaying)
        assertEquals(null, engine.state.value.channelKey)
        val before = engine.player
        engine.reconfigure(AppSettings(bufferPreset = BufferPreset.LARGE))
        assertFalse("buffer preset change must rebuild the player", before === engine.player)
        engine.release()
    }

    @Test
    fun audioLanguageForAllChannelsIsPreferred() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        assertEquals(emptyList<String>(), engine.player.trackSelectionParameters.preferredAudioLanguages)
        val before = engine.player
        engine.reconfigure(AppSettings(preferredAudioLanguage = "hi"))
        assertEquals(listOf("hi"), engine.player.trackSelectionParameters.preferredAudioLanguages)
        assertTrue("a language change must not rebuild the player", before === engine.player)
        engine.reconfigure(AppSettings(preferredAudioLanguage = null))
        assertEquals(emptyList<String>(), engine.player.trackSelectionParameters.preferredAudioLanguages)
        engine.release()
    }

    @Test
    fun subtitlesForAllChannelsTurnTextOnWithTheLanguage() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings(subtitlesForAll = true, preferredTextLanguage = "en"))
        val p = engine.player.trackSelectionParameters
        assertFalse(androidx.media3.common.C.TRACK_TYPE_TEXT in p.disabledTrackTypes)
        assertEquals(listOf("en"), p.preferredTextLanguages)
        engine.reconfigure(AppSettings(subtitlesForAll = false))
        assertTrue(androidx.media3.common.C.TRACK_TYPE_TEXT in engine.player.trackSelectionParameters.disabledTrackTypes)
        engine.release()
    }

    @Test
    fun aGiveUpTheCallerTakesOverKeepsTheSpinnerWithoutTheErrorCard() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        var asked: PlaybackIssue? = null
        engine.onGiveUp = { i, _ -> asked = i; true }
        engine.play("http://127.0.0.1:9/x", emptyMap(), "ua", "k")
        engine.gaveUp(PlaybackIssue.CHANNEL_UNAVAILABLE, "HTTP 404")
        assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, asked)
        // ExoPlayer reports the idle state after the error that led here; the spinner must outlast it.
        engine.player.prepare()
        engine.player.stop()
        engine.state.value.let {
            assertNull("no error card while the caller looks for another link", it.issue)
            assertTrue("the spinner stays", it.isBuffering)
            assertEquals("k", it.channelKey)
        }

        engine.showIssue(PlaybackIssue.CHANNEL_UNAVAILABLE, "HTTP 404")
        engine.state.value.let {
            assertEquals(PlaybackIssue.CHANNEL_UNAVAILABLE, it.issue)
            assertEquals("HTTP 404", it.issueDetail)
            assertFalse(it.isBuffering)
        }

        engine.onGiveUp = { _, _ -> false }
        engine.play("http://127.0.0.1:9/x", emptyMap(), "ua", "k")
        engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, engine.state.value.issue)
        engine.release()
    }

    /**
     * GitHub #31 (Markíza): a server that ignores the archive's query answers with its live window, so the "archive" was
     * live TV. Only the live link plus a query is judged: dedicated archive paths (timeshift_abs, /timeshift/) can look live.
     */
    @Test
    fun anArchiveQueryTheServerIgnoredIsSeenAsLive() {
        val live = "http://h/ch/playlist.m3u8?token=x"
        val start = 0L
        val end = 30 * 60_000L // a 30-minute programme
        val now = 2 * 60 * 60_000L // that started two hours ago
        fun ignored(form: String, isLive: Boolean, windowMs: Long, from: Long = start, to: Long = end) =
            archiveIgnored(form, live, isLive, windowMs, from, to, now)
        assertTrue("live window of a minute", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 60_000))
        assertTrue("the live window, sealed as a recording (playseek)", ignored("$live&playseek=0-1800", isLive = false, windowMs = 12_000))
        assertFalse("a growing list from the start (EDEM)", ignored("$live&utc=0&lutc=7200", isLive = true, windowMs = 7_000_000))
        assertFalse("a recording of the programme", ignored("$live&utc=0&lutc=7200", isLive = false, windowMs = 1_780_000))
        // Only a playseek list is sealed by Tiviate; any other short recording is a short archive, not live TV (GuideTest).
        assertFalse("a short recording, not sealed", ignored("$live&archive=0-1800", isLive = false, windowMs = 12_000))
        assertFalse("its own archive path", ignored("http://h/ch/timeshift_abs-0.m3u8", isLive = true, windowMs = 60_000))
        assertFalse("just started: can't tell yet", ignored("$live&utc=0", isLive = true, windowMs = 60_000, from = now - 5 * 60_000, to = now + 25 * 60_000))
        assertFalse("the live link itself", ignored(live, isLive = true, windowMs = 60_000))
    }

    /** A live channel on a local server, taken into the rewind buffer; returns once the player has been handed the local list. */
    private fun rewinding(server: okhttp3.mockwebserver.MockWebServer): Media3Engine {
        val video = (0..2).map { java.io.File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                if (request.path!!.startsWith("/live/")) okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(video)).setHeader("Content-Type", "video/mp2t")
                else okhttp3.mockwebserver.MockResponse().setResponseCode(404)
        }
        server.start()
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), AppSettings(liveRewind = true))
        engine.play(server.url("/live/1.ts").toString(), emptyMap(), "ua", "live1")
        val until = System.currentTimeMillis() + 15_000
        while (engine.player.currentMediaItem?.localConfiguration?.uri?.scheme != "file") {
            assertTrue("waited for the rewind buffer to start", System.currentTimeMillis() < until)
            Thread.sleep(50)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertTrue(engine.rewindBufferAlive)
        return engine
    }

    /**
     * Rewind live TV keeps its own connection to the channel. Leaving the channel for a past programme (an archive is not
     * buffered) left that connection downloading the live channel next to the archive: two connections on an account that
     * may allow one, for as long as the archive played.
     */
    @Test
    fun leavingALiveChannelForAnArchiveStopsItsRewindBuffer() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val engine = rewinding(server)
        engine.archiveSpan = 0L to 60 * 60_000L
        engine.play(server.url("/archive/1.ts").toString(), emptyMap(), "ua", "live1@0")
        assertFalse("the live channel is no longer taken in", engine.rewindBufferAlive)
        engine.release()
        server.shutdown()
    }

    /** The error card: the player lets go of the stream ("a stalled stream still holds the account's connection"), and so must the buffer. */
    @Test
    fun givingUpOnAChannelStopsItsRewindBuffer() {
        val server = okhttp3.mockwebserver.MockWebServer()
        val engine = rewinding(server)
        engine.gaveUp(PlaybackIssue.NO_CONNECTION, null)
        assertEquals(PlaybackIssue.NO_CONNECTION, engine.state.value.issue)
        assertFalse("nothing is downloaded behind the error card", engine.rewindBufferAlive)
        // "Try again" takes the channel in afresh.
        engine.retryNow()
        assertTrue(engine.rewindBufferAlive)
        engine.release()
        server.shutdown()
    }

    /**
     * The same channel started again while its rewind buffer was still filling ("Try again", a reconnect). The first start,
     * left for the second, came back empty and marked the channel as one that can't be buffered: it then played straight
     * from the provider while the second start went on taking it in, two connections on an account that may allow one.
     */
    @Test
    fun aSecondStartOfTheSameChannelWhileItsBufferFillsStillPlaysFromTheBuffer() {
        val video = (0..2).map { java.io.File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
        val server = okhttp3.mockwebserver.MockWebServer()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                okhttp3.mockwebserver.MockResponse().setBody(okio.Buffer().write(video)).setHeader("Content-Type", "video/mp2t")
                    // About half a second to be ready: the second start below comes first.
                    .throttleBody(32_000, 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        server.start()
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), okhttp3.OkHttpClient(), AppSettings(liveRewind = true))
        engine.play(server.url("/live/1.ts").toString(), emptyMap(), "ua", "live1")
        engine.retryNow() // before the first start is ready
        val until = System.currentTimeMillis() + 15_000
        while (engine.player.currentMediaItem?.localConfiguration?.uri?.scheme != "file") {
            assertTrue("plays from the buffer: ${engine.player.currentMediaItem?.localConfiguration?.uri}", System.currentTimeMillis() < until)
            Thread.sleep(50)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        engine.release()
        server.shutdown()
    }

    /**
     * Rewind live TV is for live channels. A film or an episode went into the rewind buffer first: 20 s of spinner while it
     * downloaded for nothing, then a second connection to play it.
     */
    @Test
    fun aFilmIsNotTakenThroughTheRewindBuffer() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings(liveRewind = true))
        for (film in listOf("http://127.0.0.1:9/movie/u/p/1.mp4", "http://127.0.0.1:9/series/u/p/2.ts", "http://127.0.0.1:9/movie/u/p/3")) {
            engine.play(film, emptyMap(), "ua", VOD_KEY + film)
            assertEquals("the film's own link plays at once", film, engine.player.currentMediaItem?.localConfiguration?.uri?.toString())
        }
        engine.release()
        // A live channel still waits for its buffer: nothing is handed to the player yet.
        val live = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings(liveRewind = true))
        live.play("http://127.0.0.1:9/live/u/p/1.ts", emptyMap(), "ua", "live1")
        assertNull("a live channel goes through the buffer", live.player.currentMediaItem)
        live.release()
    }

    /**
     * The player is built anew when a decoder gives way mid-stream (sound decoder failed, picture froze) or a playback
     * setting changes. An archive or a film then started again from its beginning: the place was read from the new player.
     */
    @Test
    fun anArchiveKeepsItsPlaceWhenThePlayerIsBuiltAnew() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.archiveSpan = 0L to 60 * 60_000L
        engine.play("http://127.0.0.1:9/archive/1.ts", emptyMap(), "ua", "k@0")
        engine.player.seekTo(25 * 60_000L) // the viewer is 25 minutes in
        val before = engine.player
        engine.reconfigure(AppSettings(bufferPreset = BufferPreset.LARGE))
        assertFalse(before === engine.player)
        assertEquals("the new player carries on where the old one was", 25 * 60_000L, engine.player.currentPosition)
        engine.release()
    }

    /** Live TV has no place to keep: a rebuilt player joins the live picture, as before. */
    @Test
    fun aLiveChannelStartsAtItsLiveEdgeWhenThePlayerIsBuiltAnew() {
        val engine = Media3Engine(ApplicationProvider.getApplicationContext(), HttpClients.create(), AppSettings())
        engine.play("http://127.0.0.1:9/live/1.ts", emptyMap(), "ua", "k")
        engine.reconfigure(AppSettings(bufferPreset = BufferPreset.LARGE))
        assertEquals(0L, engine.player.currentPosition)
        assertEquals("http://127.0.0.1:9/live/1.ts", engine.player.currentMediaItem?.localConfiguration?.uri?.toString())
        engine.release()
    }
}
