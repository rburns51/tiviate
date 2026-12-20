package app.tiviate.ui.diag

import app.tiviate.data.db.ChannelEntity
import app.tiviate.diag.ChannelDecoders
import app.tiviate.diag.DecoderReason
import app.tiviate.diag.DecoderVerdict
import app.tiviate.diag.PlaybackRecord
import app.tiviate.ui.t

/**
 * Sedate TV (playback-diag): every on-screen text of the playback records and of "Test This Channel", in English, in one
 * place for translation and for the copy review. Headings, buttons and action names in title case; descriptions as
 * complete, neutral sentences. Shown through t() and tf().
 */
object DiagCopy {
    // Names (screens, rows, buttons)
    const val PROBLEMS_TITLE = "Recent playback problems"
    const val TEST_THIS_CHANNEL = "Test this channel"
    const val CLEAR_RECORDS = "Clear playback records"
    const val SHOW_ALL = "Show all playback"
    const val SHOW_PROBLEMS = "Show problems only"
    const val USE_BEST = "Use the best decoder for this channel"
    const val USE_FOR_ALL = "Use it for all channels"
    const val CHANNEL_DECODER = "Decoder for this channel"
    const val CHOSEN_DECODERS = "Decoders chosen for channels"
    const val PLAYBACK_RECORD = "Playback record"
    const val TEST_AGAIN = "Test again"
    const val DONE = "Done"
    const val CANCEL = "Cancel"
    const val CLEAR = "Clear"

    // Settings rows (Playback, Advanced)
    const val PROBLEMS_HELP = "Lists recent channel starts that failed, paused to load often, or dropped many frames. The records stay on this device."
    const val TEST_HELP = "Plays the current or last channel briefly with each video decoder and compares the results."
    const val TEST_HELP_NONE = "Play a channel first. The test uses the current or last channel."

    // Records screen
    const val SUMMARY = "In the last 24 hours: %1\$d starts, median time to first picture %2\$s, %3\$d flagged as problems."
    const val SUMMARY_NO_PICTURE = "In the last 24 hours: %1\$d starts, no first picture recorded, %2\$d flagged as problems."
    const val NO_PROBLEMS = "No playback problems are recorded."
    const val NO_RECORDS = "No playback is recorded yet."
    const val RECORDS_NOTE = "Records are kept on this device for 14 days, up to 300 starts. They are included only when the log file is shared."
    const val CLEAR_CONFIRM = "Delete all playback records on this device? Decoders chosen for channels are kept."
    const val CHOICE_REMOVED = "The decoder chosen for this channel was removed."
    const val CHOICE_HELP = "Press OK to remove a choice. The channel then uses the decoder from Settings."
    const val ROW_FIRST_PICTURE = "First picture %s"
    const val ROW_NO_PICTURE = "No picture"
    const val ROW_DROPPED = "%d dropped frames"
    const val ROW_PAUSES = "%d pauses to load"
    const val ROW_PAUSE_ONE = "1 pause to load"
    const val SECONDS = "%.1f s"

    // Record details (labels)
    const val L_TIME = "Time"
    const val L_WHAT = "Playing"
    const val L_LINK = "Link"
    const val L_FORMAT = "Format"
    const val L_PICTURE = "Picture"
    const val L_BITRATE = "Bitrate"
    const val L_DECODER = "Decoder"
    const val L_SETTINGS = "Settings in use"
    const val L_START = "Start"
    const val L_DURING = "While playing"
    const val L_ENDED = "Ended"
    const val L_PROBLEM = "Problem"
    const val MEASURED = "%d kbit/s, measured"
    const val DECLARED = "%d kbit/s"
    const val NOT_KNOWN = "Not known"
    const val HARDWARE = "Hardware"
    const val SOFTWARE = "Software"
    const val INTERLACED = "Interlaced"
    const val PROGRESSIVE = "Progressive"
    const val SCAN_UNKNOWN = "Scan type not known"
    const val LINK_TEXT = "%1\$s, server code %2\$s"
    const val START_TEXT = "First data %1\$s, first picture %2\$s, first sound %3\$s, %4\$s buffered at first picture"
    const val DURING_TEXT = "%1\$d of %2\$d frames dropped, %3\$d pauses to load (%4\$s), %5\$d reconnects"
    const val RECONNECT_WHY = "Reconnects: %s"
    const val PLAYED_FOR = "%1\$s after %2\$s of playing"
    const val TUNNELING_ON = "Tunneled playback on"
    const val TUNNELING_OFF = "Tunneled playback off"
    const val REWIND_ON = "Rewind on"
    const val REWIND_OFF = "Rewind off"
    const val MATCH = "Match TV refresh rate: %s"
    const val CATCH_UP = "Catch-up"
    const val FELL_BACK = "Switched to the software decoder after the picture froze."
    const val TILE = "Multi-view, picture %d"

    // Kinds, endings, decoder reasons
    fun kind(k: PlaybackRecord.Kind): String = when (k) {
        PlaybackRecord.Kind.LIVE -> "Live TV"
        PlaybackRecord.Kind.CATCH_UP -> "Catch-up"
        PlaybackRecord.Kind.RECORDING -> "Recording"
        PlaybackRecord.Kind.FILM -> "Movie or Episode"
        PlaybackRecord.Kind.TILE -> "Multi-view"
    }

    fun ended(e: PlaybackRecord.Ended): String = when (e) {
        PlaybackRecord.Ended.CHANNEL_CHANGED -> "Channel changed"
        PlaybackRecord.Ended.STOPPED -> "Stopped"
        PlaybackRecord.Ended.BACKGROUND -> "App left the screen"
        PlaybackRecord.Ended.ERROR -> "Error"
        PlaybackRecord.Ended.APP_CLOSED -> "App closed during playback"
    }

    const val NEVER_STARTED = "Never started"

    fun reason(r: DecoderReason): String = when (r) {
        DecoderReason.DEFAULT -> "Default"
        DecoderReason.PREFERENCE -> "Prefer Software Video Decoder is on"
        DecoderReason.FALLBACK -> "Automatic switch after a frozen picture"
        DecoderReason.REMEMBERED -> "Chosen for this channel"
    }

    fun choiceName(c: ChannelDecoders.Choice): String = if (c == ChannelDecoders.Choice.SOFTWARE) SOFTWARE else HARDWARE

    // Test This Channel
    const val TEST_INTRO = "The test plays the channel without sound for about 10 seconds with each video decoder, up to 45 seconds in total. Press Back to stop at any time; what was playing before then plays again."
    const val TESTING = "Testing %1\$d of %2\$d: %3\$s"
    const val WAITING_LINE = "Closing the current connection to the provider."
    const val STOPPING = "Stopping the test."
    const val PATH_HARDWARE = "Hardware decoder"
    const val PATH_SOFTWARE = "Software decoder"
    const val PATH_TUNNELED = "Hardware decoder, tunneled"
    const val COL_PATH = "Video path"
    const val COL_FIRST = "First picture"
    const val COL_FRAMES = "Frames shown"
    const val COL_DROPPED = "Dropped"
    const val COL_PAUSES = "Pauses to load"
    const val COL_RESULT = "Result"
    const val RESULT_OK = "Played"
    const val NOT_COUNTED = "Not counted"
    const val NOT_TESTED_TIME = "Not tested: the time limit was reached."
    const val NOT_ON_DEVICE = "This device has no %s for this format."
    const val TUNNEL_NOTE = "Tunneled playback is shown for information. Its frames cannot be counted, so it is not compared."
    fun failure(f: DecoderVerdict.Failure): String = when (f) {
        DecoderVerdict.Failure.NO_DATA -> "No data from the provider"
        DecoderVerdict.Failure.STREAM_ERROR -> "Stream error"
        DecoderVerdict.Failure.FORMAT -> "Format not supported"
        DecoderVerdict.Failure.DECODER -> "Decoder failed"
        DecoderVerdict.Failure.NO_PICTURE -> "No picture"
    }
    fun path(p: DecoderVerdict.Path): String = when (p) {
        DecoderVerdict.Path.HARDWARE -> PATH_HARDWARE
        DecoderVerdict.Path.SOFTWARE -> PATH_SOFTWARE
        DecoderVerdict.Path.HARDWARE_TUNNELED -> PATH_TUNNELED
    }

    // Verdicts
    const val V_BEST = "The %s gave the best results."
    const val V_ALREADY = "The %s gave the best results, and this channel already uses it."
    const val V_NO_CHANGE = "The difference is too small to matter. No change is recommended."
    const val V_ONLY_ONE = "This device has one video decoder for this format, so there is nothing to compare. Its results are shown."
    const val V_STREAM = "The channel did not start with any decoder, and no picture data arrived. This points to a provider or stream problem, not a decoder problem."
    const val V_ALL_FAILED = "Picture data arrived, but no decoder on this device could show it."
    const val V_NO_VIDEO = "This channel has no video, so there are no video decoders to compare."
    const val V_CANCELLED = "The test was stopped."

    // Refusals
    const val R_PROTECTED = "This channel is protected (DRM), so it cannot be tested here."
    const val R_RECORDING = "A recording is using this playlist's connection to the provider. The test would interrupt it, so it did not run."
    const val R_RECORDING_STARTED = "A recording started on this playlist, so the test stopped to leave the connection to the recording."
    const val R_MULTIVIEW = "The test cannot run during multi-view. Close multi-view and try again."
    const val R_FILM = "The test cannot run while a movie, episode, or recording plays. Stop it and try again."
    const val R_NO_CHANNEL = "No channel is available to test. Play a channel first."
    const val R_LINE_BUSY = "The current connection to the provider did not close, so the test did not run."
    const val R_OTHER_PLAYBACK = "Something else started playing, so the test stopped."

    // Choices
    const val SAVED_CHANNEL = "This channel now uses the %s."
    const val ALL_CONFIRM_SOFTWARE = "Use the software video decoder for all channels? This turns on Prefer Software Video Decoder in Settings. Channels with their own decoder choice keep it."
    const val ALL_CONFIRM_HARDWARE = "Use the hardware video decoder for all channels? This turns off Prefer Software Video Decoder in Settings. Channels with their own decoder choice keep it."
    const val SAVED_ALL = "The decoder setting for all channels was changed."

    /** Channel options: the decoder chosen for [ch] (label, value, and what OK does), or null when it has none. */
    fun channelDecoderRow(ch: ChannelEntity): Triple<String, String, () -> Unit>? {
        val e = ChannelDecoders.entry(ch.playlistId, ch.stableKey) ?: return null
        return Triple(t(CHANNEL_DECODER), t(choiceName(e.choice)), { ChannelDecoders.forget(ch.playlistId, ch.stableKey) })
    }
}
