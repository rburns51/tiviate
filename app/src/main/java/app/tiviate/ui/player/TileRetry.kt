package app.tiviate.ui.player

import androidx.media3.common.PlaybackException

/**
 * Sedate TV (#41): when a multi-view tile that failed tries again. By itself three times, after 4, 8 and 16 seconds;
 * then it stops ([gaveUp]) and the tile shows a refresh icon, so a busy account is not knocked on for ever (a provider
 * that drops the oldest connection would cut off another TV each time). OK on the tile ([retryNow]) tries at once and
 * allows two more tries after it, after 4 and 8 seconds. A picture that lasts [STEADY_MS] starts the tries over; a
 * picture for a moment does not, so a line that drops every few seconds still stops. Errors no retry can fix stop at once.
 */
internal class TileRetry {
    private var waits = AUTO
    private var used = 0
    private var playingSince: Long? = null

    /** No tries left: the tile waits for OK. */
    var gaveUp = false
        private set

    /** Counts a failure at [nowMs]; the wait before the next try in ms, or null when the tile stops trying. */
    fun failed(errorCode: Int, nowMs: Long): Long? {
        playingSince?.let { if (nowMs - it >= STEADY_MS) reset() }
        playingSince = null
        if (gaveUp) return null
        if (errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED || errorCode == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED) {
            gaveUp = true
            return null
        }
        val wait = waits.getOrNull(used)
        used++
        if (wait == null) gaveUp = true
        return wait
    }

    /** The tile shows a picture from [nowMs]. */
    fun playing(nowMs: Long) { if (playingSince == null) playingSince = nowMs }

    /** OK on the tile: true when it had stopped and tries again now, with two more tries to follow. */
    fun retryNow(): Boolean {
        if (!gaveUp) return false
        gaveUp = false
        waits = AFTER_OK
        used = 0
        return true
    }

    /** A fresh start: a new channel, or Tiviate back on screen. */
    fun reset() { waits = AUTO; used = 0; gaveUp = false; playingSince = null }

    companion object {
        private val AUTO = listOf(4_000L, 8_000L, 16_000L)
        private val AFTER_OK = listOf(4_000L, 8_000L)
        const val STEADY_MS = 10_000L
    }
}
