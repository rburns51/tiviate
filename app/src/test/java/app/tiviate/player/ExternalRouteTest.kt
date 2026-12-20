package app.tiviate.player

import app.tiviate.player.ExternalRoute.Route
import app.tiviate.player.ExternalRoute.StartPath
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate reddit-fixes (B2): every way playback starts honours "Always open channels in another player". */
class ExternalRouteTest {
    @Test
    fun settingOffEverythingPlaysHereAsBefore() {
        for (path in StartPath.entries) for (handed in listOf(false, true)) for (here in listOf(false, true)) {
            assertEquals(path.name, Route.INTERNAL, ExternalRoute.forPath(path, alwaysExternal = false, handedOut = handed, playingHere = here))
        }
    }

    @Test
    fun theViewersPicksGoToTheOtherPlayer() {
        val picks = listOf(
            StartPath.CHANNEL_LIST_PICK, StartPath.ZAP_UP_DOWN, StartPath.NUMBER_ENTRY, StartPath.PREVIOUS_CHANNEL,
            StartPath.ERROR_CARD_NEXT_CHANNEL, StartPath.TV_HOME_SCREEN_ROW, StartPath.GUIDE_OK,
        )
        for (path in picks) for (handed in listOf(false, true)) {
            assertEquals(path.name, Route.EXTERNAL, ExternalRoute.forPath(path, alwaysExternal = true, handedOut = handed, playingHere = false))
        }
    }

    @Test
    fun nothingStartsHereByItselfAfterAHandOff() {
        // The reported case: the other player closed on a hiccup and Tiviate came back on screen.
        assertEquals(Route.HOLD, ExternalRoute.forPath(StartPath.RETURN_FROM_OTHER_PLAYER, alwaysExternal = true, handedOut = true, playingHere = false))
        assertEquals(Route.HOLD, ExternalRoute.forPath(StartPath.APP_START_LAST_CHANNEL, alwaysExternal = true, handedOut = false, playingHere = false))
        assertEquals(Route.HOLD, ExternalRoute.forPath(StartPath.PROFILE_PICKED, alwaysExternal = true, handedOut = false, playingHere = false))
    }

    @Test
    fun whatTheViewerChoseToWatchHereComesBackHere() {
        // Watch here, multi-view or a preview played here before Home: it plays here again.
        assertEquals(Route.INTERNAL, ExternalRoute.forPath(StartPath.RETURN_FROM_HOME, alwaysExternal = true, handedOut = false, playingHere = false))
        assertEquals(Route.INTERNAL, ExternalRoute.forPath(StartPath.WATCH_HERE_BUTTON, alwaysExternal = true, handedOut = true, playingHere = false))
        for (path in listOf(StartPath.GUIDE_PREVIEW, StartPath.LIST_AUTOPLAY_PREVIEW, StartPath.MULTI_VIEW, StartPath.BACK_TO_LIVE_FROM_ARCHIVE, StartPath.SEARCH_RESULT)) {
            assertEquals(path.name, Route.INTERNAL, ExternalRoute.forPath(path, alwaysExternal = true, handedOut = false, playingHere = false))
        }
    }

    @Test
    fun engineRestartsOnlyRestartWhatAlreadyPlaysHere() {
        val restarts = StartPath.entries.filter { it.origin == null }
        assertEquals(7, restarts.size)
        for (path in restarts) {
            assertEquals(path.name, Route.INTERNAL, ExternalRoute.forPath(path, alwaysExternal = true, handedOut = false, playingHere = true))
            assertEquals(path.name, Route.HOLD, ExternalRoute.forPath(path, alwaysExternal = true, handedOut = true, playingHere = false))
        }
    }
}
