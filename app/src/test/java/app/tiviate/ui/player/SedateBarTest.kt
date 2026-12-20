package app.tiviate.ui.player

import app.tiviate.data.SEDATE_BAR_ADVANCED
import app.tiviate.data.SEDATE_BAR_CARDS
import app.tiviate.data.SEDATE_BAR_HIDDEN
import app.tiviate.data.mergeCardOrder
import app.tiviate.data.record.RecordingResume
import app.tiviate.data.record.Recordings
import app.tiviate.player.SeekInfo
import app.tiviate.ui.organise.nextBarPlace
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Sedate TV's fullscreen bar on a TV: which buttons show and where, the words on them, and the one progress line. */
class SedateBarTest {
    /** Every button a channel with a guide, recordings and three earlier channels offers. */
    private val all = listOf(
        "option_channels", "option_guide", "option_recordings", "option_exit", "option_playpause", "option_reload", "option_audio", "option_previous",
        "option_subtitles", "option_audio_sync", "option_pip", "option_display", "option_zoom", "option_quality", "option_stats", "option_sleep",
        "option_screen_off", "option_multiview", "option_record", "option_favorite", "option_external", "option_channel", "option_search", "option_settings",
        "option_recent", "option_test_channel",
    )
    private fun tiles(available: List<String> = all, open: Boolean = false, hidden: Set<String> = SEDATE_BAR_HIDDEN, advanced: Set<String> = SEDATE_BAR_ADVANCED) =
        SedateBar.tiles(available, SEDATE_BAR_CARDS, hidden, advanced, open)

    private val bar = listOf("option_guide", "option_playpause", "option_record", "option_previous", "option_recent", "option_favorite", "option_multiview", "option_subtitles", "option_sleep")
    private val inside = listOf("option_test_channel", "option_reload", "option_display", "option_screen_off", "option_pip", "option_audio", "option_audio_sync", "option_quality", "option_stats", "option_channel", "option_external")

    @Test
    fun theBarIsRobertsTenButtonsWithAdvancedLast() {
        assertEquals(bar + "option_advanced", tiles())
    }

    @Test
    fun openedAdvancedIsGoneAndItsTenButtonsStandInItsPlace() {
        assertEquals(bar + inside, tiles(open = true))
        assertEquals(inside, SedateBar.members(all, SEDATE_BAR_CARDS, SEDATE_BAR_HIDDEN, SEDATE_BAR_ADVANCED))
    }

    @Test
    fun backToLiveSitsRightAfterPause() {
        val t = tiles(all + "option_live")
        assertEquals("option_live", t[t.indexOf("option_playpause") + 1])
    }

    @Test
    fun theHiddenSixNeverShow() {
        for (open in listOf(false, true)) for (tag in listOf("option_exit", "option_zoom", "option_channels", "option_search", "option_recordings", "option_settings")) {
            assertFalse(tag, tag in tiles(open = open))
        }
    }

    @Test
    fun withoutATvGuideSettingsAndChannelsStayReachable() {
        val t = tiles(all - "option_guide")
        assertTrue("option_settings" in t)
        assertTrue("option_channels" in t)
        assertFalse("option_search" in t)
    }

    @Test
    fun noAdvancedButtonWithNothingInsideOrWhenHidden() {
        assertFalse("option_advanced" in tiles(advanced = emptySet()))
        val hidden = tiles(hidden = SEDATE_BAR_HIDDEN + "option_advanced", open = true)
        assertFalse("option_advanced" in hidden)
        assertEquals(bar, hidden)
    }

    @Test
    fun aButtonTheViewerMovedOutOfAdvancedIsInTheBar() {
        val t = tiles(advanced = SEDATE_BAR_ADVANCED - "option_stats")
        assertTrue("option_stats" in t)
        assertTrue(t.indexOf("option_stats") > t.indexOf("option_advanced")) // the order is the list's order
    }

    @Test
    fun okInSettingsMovesAButtonBarThenAdvancedThenHidden() {
        var place = emptySet<String>() to emptySet<String>()
        place = nextBarPlace("option_stats", place.first, place.second)
        assertEquals(setOf("option_stats") to emptySet<String>(), place)
        place = nextBarPlace("option_stats", place.first, place.second)
        assertEquals(emptySet<String>() to setOf("option_stats"), place)
        place = nextBarPlace("option_stats", place.first, place.second)
        assertEquals(emptySet<String>() to emptySet<String>(), place)
        assertEquals(emptySet<String>() to setOf("option_advanced"), nextBarPlace("option_advanced", emptySet(), emptySet()))
        assertEquals(emptySet<String>() to emptySet<String>(), nextBarPlace("option_advanced", emptySet(), setOf("option_advanced")))
    }

    @Test
    fun aSavedOrderGetsAButtonAddedLaterWhereItSitsByDefault() {
        val saved = SEDATE_BAR_CARDS - "option_recent"
        assertEquals(SEDATE_BAR_CARDS, mergeCardOrder(saved, SEDATE_BAR_CARDS))
        assertEquals(SEDATE_BAR_CARDS.size, SEDATE_BAR_CARDS.toSet().size)
        assertTrue(SEDATE_BAR_CARDS.containsAll(SEDATE_BAR_ADVANCED + SEDATE_BAR_HIDDEN))
    }

    @Test
    fun namesAreTitleCaseAndThreeAreShort() {
        // Title case is Sedate TV's English only (headingCase); the plain build keeps the words as they are.
        org.junit.Assume.assumeTrue(app.tiviate.BuildConfig.SEDATE)
        assertEquals("TV Guide", SedateBar.title("option_guide", "TV guide", ))
        assertEquals("Last Channel", SedateBar.title("option_previous", "Last channel"))
        assertEquals("Multi-View", SedateBar.title("option_multiview", "Multi-view"))
        assertEquals("Back to Live", SedateBar.title("option_live", "Back to live"))
        assertEquals("Exit", SedateBar.title("option_exit", "Exit Tiviate"))
        assertEquals("This Channel", SedateBar.title("option_channel", "Channel options"))
        assertEquals("Mini Picture", SedateBar.title("option_pip", "Picture-in-picture"))
    }

    @Test
    fun theAppsOwnWordsUnderAButtonAreTitleCaseAChannelsNameIsLeftAlone() {
        org.junit.Assume.assumeTrue(app.tiviate.BuildConfig.SEDATE) // title case is Sedate TV's English only
        assertEquals("Not Added", SedateBar.value("option_favorite", "Not added"))
        assertEquals("30 Min Left", SedateBar.value("option_sleep", "30 min left"))
        assertEquals("0:48 Behind", SedateBar.value("option_playpause", "0:48 behind"))
        assertEquals("3 Channels", SedateBar.value("option_recent", "3 channels"))
        assertEquals("fox news hd", SedateBar.value("option_previous", "fox news hd"))
        assertNull(SedateBar.value("option_guide", null))
    }

    @Test
    fun lengthsReadInWords() {
        assertEquals(listOf("5 min", "10 min", "15 min", "30 min", "1 hour", "1 hour 30 min", "2 hours"), SedateBar.LONGER.map(SedateBar::length))
        assertEquals("4 hours", SedateBar.length(240))
    }

    @Test
    fun recordOffersUntilItEndsFirstThenSevenLongerEnds() {
        val ends = SedateBar.recordEnds(1_000_000)
        assertEquals(0 to 1_000_000L, ends.first())
        assertEquals(8, ends.size)
        assertEquals(120 to 1_000_000L + 120 * 60_000L, ends.last())
    }

    private val hour = 3_600_000L

    @Test
    fun liveTheLineIsTheProgrammesProgressWithNoMarks() {
        val l = SedateBar.line(0, hour, hour / 2, SeekInfo(positionMs = 295_000, durationMs = 300_000, live = true))
        assertEquals(0.5f, l.play, 0.001f)
        assertNull(l.live); assertNull(l.held); assertFalse(l.head); assertEquals(0, l.behindMs)
        assertEquals(0.25f, SedateBar.line(0, hour, hour / 4, null).play, 0.001f)
    }

    @Test
    fun behindLiveTheLineShowsWhereYouAreWhereLiveIsAndWhatIsHeld() {
        // Half past: watching 6 minutes back, with 12 minutes of rewind held.
        val l = SedateBar.line(0, hour, hour / 2, SeekInfo(positionMs = 6 * 60_000, durationMs = 12 * 60_000, live = true, rewound = true))
        assertEquals(0.5f, l.live!!, 0.001f)
        assertEquals(0.4f, l.play, 0.001f)
        assertEquals(0.3f, l.held!!, 0.001f)
        assertEquals(6 * 60_000L, l.behindMs)
        assertTrue(l.head)
    }

    @Test
    fun rewindFromBeforeTheProgrammeStartedStopsAtTheLinesStart() {
        val l = SedateBar.line(0, hour, 60_000, SeekInfo(positionMs = 0, durationMs = 5 * 60_000, live = true, rewound = true))
        assertEquals(0f, l.play, 0f)
        assertEquals(0f, l.held!!, 0f)
    }

    @Test
    fun withNoGuideTheLineIsTheRewindItself() {
        assertNull(SedateBar.line(null))
        assertNull(SedateBar.line(SeekInfo(positionMs = 5, durationMs = 10, live = false)))
        val l = SedateBar.line(SeekInfo(positionMs = 150_000, durationMs = 300_000, live = true, rewound = true))!!
        assertEquals(0.5f, l.play, 0.001f)
        assertEquals(1f, l.live!!, 0f)
        assertEquals(150_000L, l.behindMs)
    }

    @Test
    fun aStreamsOwnSmallLagIsNotBehindLive() {
        assertEquals(0, SedateBar.behindMs(SeekInfo(positionMs = 280_000, durationMs = 300_000, live = true)))
        assertEquals(20_000, SedateBar.behindMs(SeekInfo(positionMs = 280_000, durationMs = 300_000, live = true, rewound = true)))
        assertEquals(0, SedateBar.behindMs(SeekInfo(positionMs = 1, durationMs = 300_000, live = false, rewound = true)))
    }

    @Test
    fun anArchiveProgrammeShowsHowFarInYouAre() {
        assertEquals(0.25f, SedateBar.archiveLine(SeekInfo(positionMs = 15 * 60_000, durationMs = hour, live = false), hour).play, 0.001f)
    }

    @Test
    fun aRecordingMadeLongerEndsAtTheLaterTime() {
        assertEquals(1_000L, Recordings.endOf(7, 1_000))
        Recordings.later[7] = 5_000
        try {
            assertEquals(5_000L, Recordings.endOf(7, 1_000))
            assertEquals(9_000L, Recordings.endOf(7, 9_000)) // never earlier than it was
            assertEquals(1_000L, Recordings.endOf(8, 1_000)) // another recording's is its own
        } finally {
            Recordings.later -= 7
        }
    }

    @Test
    fun aDropAfterTheOldEndIsStillWaitedForOnceTheRecordingWasMadeLonger() = runBlocking {
        var clock = 0L
        var passes = 0
        suspend fun run(later: (Long) -> Long) = RecordingResume.untilTheEnd(
            untilMs = 60_000, clock = { clock }, later = later, online = { true }, pause = { clock += it }, onDrop = {},
        ) {
            passes++
            if (passes == 1) { clock = 90_000; throw java.net.SocketTimeoutException("lost") }
            "done"
        }
        assertEquals("done", run { 600_000 })
        assertEquals(2, passes)
        clock = 0; passes = 0
        val failed = runCatching { run { it } }.exceptionOrNull()
        assertTrue(failed is IOException) // not made longer: past its end, the failure ends it as before
    }
}
