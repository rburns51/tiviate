package app.tiviate.player

import app.tiviate.data.db.ChannelEntity

/**
 * Sedate TV (reddit-fixes, report B2): where a channel plays when "Always open channels in another player" is on.
 *
 * Reported: "when the channel has a slight hiccup it switches back to the built-in player". The other player (VLC, MX
 * Player) closes on a stream error and Tiviate comes back on screen; Tiviate then started the channel it was playing
 * before the hand-off in its own player. Now a channel is never started in Tiviate's own player by itself while the
 * setting is on: the viewer's picks go to the other player, and what Tiviate would start on its own (coming back from the
 * other player, the app's start) stops and says so, with "Open in the other player" and "Watch here".
 */
object ExternalRoute {
    enum class Route {
        /** Tiviate's own player, as before. */
        INTERNAL,
        /** Hand the channel to the other player (the one picked last time). */
        EXTERNAL,
        /** Nothing plays; the player screen says the channel opens in the other player and offers both. */
        HOLD,
    }

    /**
     * [handedOut]: this channel was handed to the other player and has not played here since. Engine-level restarts
     * (retries, reconnects, failover) never come through here: they only restart what already plays in Tiviate.
     */
    fun decide(alwaysExternal: Boolean, origin: TuneOrigin, handedOut: Boolean): Route = when {
        !alwaysExternal -> Route.INTERNAL
        origin == TuneOrigin.VIEWER -> Route.EXTERNAL
        origin == TuneOrigin.WATCH_HERE -> Route.INTERNAL
        origin == TuneOrigin.START -> Route.HOLD
        // Back on screen: what was playing here plays again; what was handed to the other player waits for the viewer.
        origin == TuneOrigin.RESUME -> if (handedOut) Route.HOLD else Route.INTERNAL
        // Previews (the guide, the list's autoplay), multi-view, back to live from the archive: Tiviate's own by design.
        else -> Route.INTERNAL
    }

    /** Every way playback starts, with the origin it reaches [decide] with (null: an engine-level restart). For the tests and the report. */
    enum class StartPath(val origin: TuneOrigin?) {
        CHANNEL_LIST_PICK(TuneOrigin.VIEWER),
        ZAP_UP_DOWN(TuneOrigin.VIEWER),
        NUMBER_ENTRY(TuneOrigin.VIEWER),
        PREVIOUS_CHANNEL(TuneOrigin.VIEWER),
        ERROR_CARD_NEXT_CHANNEL(TuneOrigin.VIEWER),
        TV_HOME_SCREEN_ROW(TuneOrigin.VIEWER),
        GUIDE_OK(TuneOrigin.VIEWER),
        APP_START_LAST_CHANNEL(TuneOrigin.START),
        PROFILE_PICKED(TuneOrigin.START),
        RETURN_FROM_OTHER_PLAYER(TuneOrigin.RESUME),
        RETURN_FROM_HOME(TuneOrigin.RESUME),
        WATCH_HERE_BUTTON(TuneOrigin.WATCH_HERE),
        GUIDE_PREVIEW(TuneOrigin.APP),
        LIST_AUTOPLAY_PREVIEW(TuneOrigin.APP),
        MULTI_VIEW(TuneOrigin.APP),
        BACK_TO_LIVE_FROM_ARCHIVE(TuneOrigin.APP),
        SEARCH_RESULT(TuneOrigin.APP),
        RETRY_AFTER_ERROR(null),
        TRY_AGAIN_BUTTON(null),
        KEEP_TRYING_CARD(null),
        STALL_RECONNECT(null),
        OTHER_FORMAT_FALLBACK(null),
        BACKUP_SERVER_OR_OTHER_PLAYLIST(null),
        DECODER_SWITCH(null),
    }

    /** The route for [path]; engine-level restarts stay where the stream plays now ([playingHere]) and never start one. */
    fun forPath(path: StartPath, alwaysExternal: Boolean, handedOut: Boolean, playingHere: Boolean): Route =
        path.origin?.let { decide(alwaysExternal, it, handedOut) } ?: if (playingHere || !alwaysExternal) Route.INTERNAL else Route.HOLD
}

/** Who asked for a channel ([PlayerController.tune]). */
enum class TuneOrigin {
    /** The viewer picked or zapped to it. */
    VIEWER,
    /** The app's own start (the last channel), or a profile just picked. */
    START,
    /** Coming back on screen ([PlayerController.resumeAfterHidden]). */
    RESUME,
    /** "Watch here" on the card that says the channel opens in another player. */
    WATCH_HERE,
    /** Anything else: previews, multi-view, back to live. Always Tiviate's own player. */
    APP,
}

/** The channel the player screen shows the "opens in another player" card for, and why. */
data class Outside(val channel: ChannelEntity, val why: Why, val userAgent: String?) {
    enum class Why { OPENED, RETURNED, START, NO_PLAYER }
}
