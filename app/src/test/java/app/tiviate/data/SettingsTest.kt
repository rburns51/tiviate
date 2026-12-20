package app.tiviate.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsTest {

    /** Crash report (0.8.0, an H96 box with a full disk): a setting that can't be saved is lost, not the app. */
    @Test
    fun aSettingThatCantBeSavedDoesNotCloseTiviate() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val notAFolder = File(context.filesDir, "plain-file-${System.nanoTime()}").apply { writeText("x") }
        val store = SettingsStore.forFile(File(notAFolder, "settings.preferences_pb")) // can't be written
        store.update { it.copy(numberEachGroup = true) } // must not throw
    }

    /** A settings file cut off by a kill mid-write or a flash error: Tiviate starts with the defaults, not a crash on every start. */
    @Test
    fun aDamagedSettingsFileStartsFromTheDefaults() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.filesDir, "settings-damaged-${System.nanoTime()}.preferences_pb")
        file.writeBytes(byteArrayOf(0x0A, 0x7F, 0x01, 0x02, 0x03)) // a record that claims 127 bytes and ends after 3
        val store = SettingsStore.forFile(file)
        assertEquals(AppSettings().numberEachGroup, store.settings.first().numberEachGroup)
        store.update { it.copy(numberEachGroup = true) }
        assertTrue("saving works again", store.settings.first().numberEachGroup)
    }

    /** Owner (0.7.7): features most viewers never find in Settings are on, also on earlier installs, once. */
    @Test
    fun usefulFeaturesAreOnAlsoForEarlierInstallsOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        fun AppSettings.allOn() = searchFavoritesFirst && showCatchupGroup && plainChannelNames && looseGuideMatch &&
            sportsBestQuality && homeWatchNext && filmSpeed && downloads
        val fresh = SettingsStore.forFile(File(context.filesDir, "settings-on-${System.nanoTime()}.preferences_pb"))
        assertTrue("a new install", fresh.settings.first().allOn())

        val earlier = SettingsStore.forFile(File(context.filesDir, "settings-old-${System.nanoTime()}.preferences_pb"))
        // An earlier Tiviate saved every setting, these as off.
        earlier.importRaw(
            listOf("search_favorites_first", "show_catchup_group", "plain_channel_names", "loose_guide_match", "sports_best_quality",
                "home_watch_next", "film_speed", "downloads").associateWith { false } + mapOf("tunneling" to false),
        )
        earlier.turnOnNewDefaults()
        assertTrue("turned on once", earlier.settings.first().allOn())
        assertFalse("other settings stay", earlier.settings.first().tunneling)
        earlier.update { it.copy(downloads = false) } // the viewer turns one off again
        earlier.turnOnNewDefaults()
        assertFalse("not turned on twice", earlier.settings.first().downloads)
    }

    /**
     * Reddit (Cool_Preference4053, 7 Dec 2026): Settings drew its switches from the defaults first and the saved values a
     * moment later. The store remembers what it read last, for a screen's first frame.
     */
    @Test
    fun theLatestSettingsReadAreAtHandForAScreensFirstFrame() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-latest-${System.nanoTime()}.preferences_pb"))
        store.update { it.copy(playInSettings = true, confirmExit = false) }
        store.settings.first()
        assertTrue(store.latest.playInSettings)
        assertTrue(!store.latest.confirmExit)
    }

    @Test
    fun defaultsThenUpdatePersists() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File(context.filesDir, "settings-test-${System.nanoTime()}.preferences_pb")
        val store = SettingsStore.forFile(file)

        val defaults = store.settings.first()
        assertNull(defaults.activePlaylistId)
        assertEquals(BufferPreset.MEDIUM, defaults.bufferPreset)
        assertFalse(defaults.tunneling)
        assertEquals(4_000, defaults.bannerTimeoutMs)
        assertFalse("TV-guide start is the default", defaults.startFullscreen)

        store.update { it.copy(activePlaylistId = 7, bufferPreset = BufferPreset.LARGE, lastChannelKey = "x:6775", lastGroup = "Sports") }
        val updated = store.settings.first()
        assertEquals(7L, updated.activePlaylistId)
        assertEquals(BufferPreset.LARGE, updated.bufferPreset)
        assertEquals("x:6775", updated.lastChannelKey)
        assertEquals("Sports", updated.lastGroup)

        store.update { it.copy(lastGroup = null) }
        assertNull(store.settings.first().lastGroup)
    }

    @Test
    fun leftRightZapIsOffAndTheGuideOnByDefault() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-lr-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertTrue(!d.leftRightZap && d.guideScreen && !d.leftToArchive && !d.invertChannelKeys && !d.okOpensChannelList)
        store.update { it.copy(leftRightZap = true, guideScreen = false, leftToArchive = true, invertChannelKeys = true, okOpensChannelList = true) }
        val s = store.settings.first()
        assertTrue(s.leftRightZap && !s.guideScreen && s.leftToArchive && s.invertChannelKeys && s.okOpensChannelList)
    }

    @Test
    fun highestQualityIsTheDefaultAndAutomaticIsKept() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-q-${System.nanoTime()}.preferences_pb"))
        assertTrue("best quality unless the viewer picks automatic", store.settings.first().highestQuality)
        store.update { it.copy(highestQuality = false) }
        assertTrue("automatic is remembered", !store.settings.first().highestQuality)
    }

    @Test
    fun b1SettingsHaveDefaultsAndPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-b1-${System.nanoTime()}.preferences_pb"))

        val d = store.settings.first()
        assertTrue("exit asks for a second Back", d.confirmExit)
        assertEquals(UpDownMode.UP_NEXT_DOWN_OPTIONS, d.upDownMode)
        assertNull(d.preferredAudioLanguage)
        assertFalse(d.subtitlesForAll)
        assertNull(d.preferredTextLanguage)
        assertEquals(DisplayMode.FIT, d.displayMode)
        assertEquals(100, d.zoomPercent)
        assertFalse(d.autoStartOnBoot)
        assertEquals(1, d.epgPastDays)
        assertTrue(d.updateOnStart)
        assertEquals(12, d.updateIntervalHours)

        store.update {
            it.copy(
                confirmExit = false, upDownMode = UpDownMode.ZAP, preferredAudioLanguage = "hi", subtitlesForAll = true,
                preferredTextLanguage = "en", displayMode = DisplayMode.RATIO_16_9, zoomPercent = 120, autoStartOnBoot = true,
                epgPastDays = 3, updateOnStart = false, updateIntervalHours = 24,
            )
        }
        val s = store.settings.first()
        assertFalse(s.confirmExit)
        assertEquals(UpDownMode.ZAP, s.upDownMode)
        assertEquals("hi", s.preferredAudioLanguage)
        assertTrue(s.subtitlesForAll)
        assertEquals("en", s.preferredTextLanguage)
        assertEquals(DisplayMode.RATIO_16_9, s.displayMode)
        assertEquals(120, s.zoomPercent)
        assertTrue(s.autoStartOnBoot)
        assertEquals(3, s.epgPastDays)
        assertFalse(s.updateOnStart)
        assertEquals(24, s.updateIntervalHours)

        store.update { it.copy(preferredAudioLanguage = null) }
        assertNull("Reset clears the language", store.settings.first().preferredAudioLanguage)
    }

    @Test
    fun bufferSizesSmallToVeryLarge() {
        assertEquals(listOf(5_000, 20_000, 750, 2_000), BufferPreset.SMALL.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(15_000, 40_000, 1_500, 3_000), BufferPreset.MEDIUM.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(30_000, 90_000, 2_500, 5_000), BufferPreset.LARGE.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals(listOf(60_000, 180_000, 4_000, 8_000), BufferPreset.VERY_LARGE.let { listOf(it.minMs, it.maxMs, it.startMs, it.restartMs) })
        assertEquals("older installs keep their choice", BufferPreset.LARGE, BufferPreset.fromStored("STABLE"))
        assertEquals(BufferPreset.SMALL, BufferPreset.fromStored("FAST"))
        assertEquals(BufferPreset.MEDIUM, BufferPreset.fromStored("NORMAL"))
        assertEquals(BufferPreset.MEDIUM, BufferPreset.fromStored(null))
    }

    @Test
    fun partlyDoneSettingsHaveDefaultsAndPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-pd-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertEquals(50, d.recentCount)
        assertEquals(5, d.recentDelaySec)
        assertTrue(d.listShowProgramme)
        assertTrue(d.listShowDescription)
        assertEquals(GuideHighlight.ON_AIR, d.guideHighlight)
        assertEquals("an idle menu or list hides after 10 s (owner, GitHub discussion #42); Sedate TV 15 s (round 8)", PanelTimeout.default(app.tiviate.BuildConfig.SEDATE), d.panelTimeoutSec)
        assertEquals(emptyMap<String, DisplayMode>(), d.channelDisplayModes)

        store.update {
            it.copy(
                recentCount = 100, recentDelaySec = 10, listShowProgramme = false, listShowDescription = false,
                guideHighlight = GuideHighlight.PROGRESS, panelTimeoutSec = 20,
                channelDisplayModes = mapOf("1:x:9" to DisplayMode.RATIO_4_3, "1:t:abc|news" to DisplayMode.ZOOM),
            )
        }
        val s = store.settings.first()
        assertEquals(100, s.recentCount)
        assertEquals(10, s.recentDelaySec)
        assertFalse(s.listShowProgramme)
        assertFalse(s.listShowDescription)
        assertEquals(GuideHighlight.PROGRESS, s.guideHighlight)
        assertEquals(20, s.panelTimeoutSec)
        assertEquals(mapOf("1:x:9" to DisplayMode.RATIO_4_3, "1:t:abc|news" to DisplayMode.ZOOM), s.channelDisplayModes)
        assertEquals("a channel's own mode wins", DisplayMode.RATIO_4_3, s.displayModeFor("1:x:9"))
        assertEquals("others use the all-channels mode", DisplayMode.FIT, s.displayModeFor("1:x:10"))
    }

    @Test
    fun cardsAddedInAnUpdateKeepTheirDefaultPlace() {
        val defaults = listOf("channels", "guide", "pause", "audio")
        assertEquals(listOf("channels", "pause", "guide", "audio"), mergeCardOrder(listOf("pause", "guide", "audio"), defaults))
        assertEquals("unknown cards are dropped", listOf("channels", "guide", "pause", "audio"), mergeCardOrder(listOf("audio", "old"), defaults))
    }

    @Test
    fun sportsScoresAreOffAndTheLeaguesFollowTheCountryUntilPicked() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-sp-${System.nanoTime()}.preferences_pb"))
        val d = store.settings.first()
        assertFalse("nothing is asked of ESPN until turned on", d.sportsScores)
        assertTrue("Sports shows until the viewer turns it off", d.showSports)
        store.update { it.copy(showSports = false) }
        assertFalse("off stays off", store.settings.first().showSports)
        store.update { it.copy(showSports = true) }
        assertNull("the country's leagues until the viewer picks", d.sportsLeagues)
        assertEquals(emptySet<String>(), d.sportsTeams)

        val arsenal = "soccer/eng.1\u001F359\u001FArsenal"
        store.update { it.copy(sportsScores = true, sportsLeagues = setOf("racing/f1"), sportsTeams = setOf(arsenal)) }
        val s = store.settings.first()
        assertTrue(s.sportsScores)
        assertEquals(setOf("racing/f1"), s.sportsLeagues)
        assertEquals(setOf(arsenal), s.sportsTeams)

        store.update { it.copy(sportsLeagues = emptySet()) }
        assertEquals("every league turned off stays off", emptySet<String>(), store.settings.first().sportsLeagues)
        store.update { it.copy(sportsLeagues = null) }
        assertNull("back to the country's leagues", store.settings.first().sportsLeagues)
    }

    @Test
    fun failoverToOtherPlaylistsIsOnByDefaultAndPersists() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-fo-${System.nanoTime()}.preferences_pb"))
        assertTrue(store.settings.first().failoverToOtherPlaylists)
        store.update { it.copy(failoverToOtherPlaylists = false) }
        assertFalse(store.settings.first().failoverToOtherPlaylists)
    }

    @Test
    fun recentSearchesPutTheNewestFirstWithoutRepeats() {
        assertEquals(listOf("bbc"), rememberSearch(emptyList(), "  bbc "))
        assertEquals(listOf("BBC", "sky"), rememberSearch(listOf("sky", "bbc"), "BBC"))
        assertEquals(listOf("sky"), rememberSearch(listOf("sky"), "   "))
        val full = (1..MAX_RECENT_SEARCHES).map { "q$it" }
        assertEquals(listOf("new") + full.dropLast(1), rememberSearch(full, "new"))
    }

    @Test
    fun searchSettingsPersist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-search-${System.nanoTime()}.preferences_pb"))
        val defaults = store.settings.first()
        assertTrue("on since 0.7.7", defaults.searchFavoritesFirst)
        assertTrue(defaults.searchHistoryOn)
        assertTrue(defaults.guideDescriptions)
        assertFalse(defaults.preferSoftwareAudio)
        store.update { it.copy(searchFavoritesFirst = false, recentSearches = listOf("news", "sport"), guideDescriptions = false, preferSoftwareAudio = true) }
        val saved = store.settings.first()
        assertFalse(saved.searchFavoritesFirst)
        assertEquals(listOf("news", "sport"), saved.recentSearches)
        assertFalse(saved.guideDescriptions)
        assertTrue(saved.preferSoftwareAudio)
    }

    @Test
    fun watchedProgrammesKeepTheNewestOncePerShowing() = runBlocking {
        val news = WatchedProgramme(1_000, 2_000, 1, "bbc", "BBC One", "News")
        var history = rememberProgramme(emptyList(), news)
        history = rememberProgramme(history, WatchedProgramme(3_000, 4_000, 1, "sky", "Sky", "Football"))
        history = rememberProgramme(history, news) // watched again: moves to the top, not twice
        assertEquals(listOf("News", "Football"), history.mapNotNull(WatchedProgramme::decode).map { it.title })
        assertEquals(news, WatchedProgramme.decode(history.first()))
        val many = (1..40).fold(emptyList<String>()) { h, i -> rememberProgramme(h, news.copy(startMs = i.toLong())) }
        assertEquals(MAX_PROGRAMME_HISTORY, many.size)

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-programmes-${System.nanoTime()}.preferences_pb"))
        store.update { it.copy(programmeHistory = history) }
        assertEquals(history, store.settings.first().programmeHistory)
    }

    /** Settings → Appearance → Style: Classic until the viewer picks Minimalist; the choice is kept, and a value this version doesn't know is Classic. */
    @Test
    fun theStyleIsClassicUntilChosenAndIsKept() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = SettingsStore.forFile(File(context.filesDir, "settings-style-${System.nanoTime()}.preferences_pb"))
        assertEquals("a new install", app.tiviate.SedateLook.DEFAULT_UI_STYLE, store.settings.first().uiStyle)
        store.update { it.copy(uiStyle = UiStyle.MINIMALIST) }
        assertEquals("kept", UiStyle.MINIMALIST, store.settings.first().uiStyle)
        store.importRaw(mapOf("ui_style" to "A_LATER_STYLE"))
        assertEquals("an unknown style", app.tiviate.SedateLook.DEFAULT_UI_STYLE, store.settings.first().uiStyle)
    }
}
