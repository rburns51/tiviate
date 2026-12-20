package app.tiviate.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException

/** Exponential backoff for reconnecting a failed stream: 1, 2, 4, 8, 16 s, then give up. */
class RetryPolicy(private val delaysMs: List<Long> = listOf(1_000, 2_000, 4_000, 8_000, 16_000)) {
    fun nextDelay(attempt: Int): Long? = delaysMs.getOrNull(attempt)

    companion object {
        /**
         * Slower, longer schedule (~83 s) for "account busy" refusals: the stream is fine, another
         * session holds the account's only connection and usually frees it within a minute.
         */
        fun accountBusy() = RetryPolicy(listOf(3_000, 5_000, 8_000, 10_000, 12_000, 15_000, 15_000, 15_000))
    }
}

/**
 * Why a channel isn't playing, in words a viewer understands. Each issue carries its own retry
 * schedule: an account busy elsewhere is worth waiting for; a channel that's down at the provider is not.
 */
enum class PlaybackIssue(val title: String, val body: String, val retry: RetryPolicy, val longRetry: Boolean = false) {
    CHANNEL_UNAVAILABLE(
        "This channel isn't available right now",
        "Your provider couldn't start this channel. It is probably down at the provider's end — other channels should still play.",
        RetryPolicy(listOf(1_000, 3_000)),
    ),
    ACCOUNT_BUSY(
        "Your account is in use elsewhere",
        "Your provider allows a limited number of connections and another device is using it. Close the other player, then try again.",
        RetryPolicy.accountBusy(),
        longRetry = true,
    ),
    ACCESS_DENIED(
        "Your provider denied access",
        "Your subscription may have expired, or this channel isn't part of your package.",
        RetryPolicy(listOf(2_000)),
    ),
    NO_CONNECTION(
        "Can't reach the stream",
        "Check that this device is connected to the internet. Tiviate keeps trying automatically.",
        RetryPolicy(),
    ),
    UNSUPPORTED_FORMAT(
        "This device can't play this channel",
        "The channel uses a format this TV can't decode. Try opening it in another player.",
        RetryPolicy(emptyList()),
    ),
    DRM_REFUSED(
        "This channel's protection couldn't be unlocked",
        "The channel is protected (DRM) and its licence or keys weren't accepted. The keys in your playlist may be out of date, or this device doesn't support this protection.",
        RetryPolicy(emptyList()),
    ),
    UNKNOWN(
        "Playback stopped",
        "Something went wrong while playing this channel.",
        RetryPolicy(),
    ),
    ;

    companion object {
        fun classify(httpStatus: Int?, errorCode: Int): PlaybackIssue = when {
            errorCode in PlaybackException.ERROR_CODE_DRM_UNSPECIFIED..PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> DRM_REFUSED
            httpStatus == 458 || httpStatus == 407 || httpStatus == 429 || httpStatus == 509 -> ACCOUNT_BUSY
            httpStatus == 401 || httpStatus == 403 -> ACCESS_DENIED
            httpStatus != null && httpStatus >= 400 -> CHANNEL_UNAVAILABLE
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                errorCode == PlaybackException.ERROR_CODE_TIMEOUT -> NO_CONNECTION
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> UNSUPPORTED_FORMAT
            else -> UNKNOWN
        }
    }
}

/**
 * Detects streams that are stuck: buffering for longer than [bufferingLimitMs], or "playing" while the
 * position hasn't moved for [frozenLimitMs] (a frozen picture). Fed once per second by the engine.
 */
class StallWatchdog(bufferingLimitMs: Long = 20_000, private val frozenLimitMs: Long = 10_000) {
    /** Sedate TV (playback-fix): set per item ([StallAllowance]: a minute for a file, 20 s for live TV). */
    var bufferingLimitMs: Long = bufferingLimitMs
    private var bufferingSince: Long? = null
    private var lastPosition: Long = Long.MIN_VALUE
    private var lastAdvanceAt: Long? = null

    /** Returns true when the stream should be re-prepared. */
    fun onSample(nowMs: Long, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long): Boolean {
        if (isBuffering) {
            val since = bufferingSince ?: nowMs.also { bufferingSince = it }
            if (nowMs - since >= bufferingLimitMs) return trigger()
        } else {
            bufferingSince = null
        }

        if (isPlaying) {
            if (positionMs != lastPosition || lastAdvanceAt == null) {
                lastPosition = positionMs
                lastAdvanceAt = nowMs
            } else if (nowMs - lastAdvanceAt!! >= frozenLimitMs) {
                return trigger()
            }
        } else if (!isBuffering) {
            lastAdvanceAt = null // paused: nothing to watch
        }
        return false
    }

    fun reset() {
        bufferingSince = null
        lastPosition = Long.MIN_VALUE
        lastAdvanceAt = null
    }

    private fun trigger(): Boolean {
        reset()
        return true
    }
}

/**
 * The picture stopped while the sound plays on (Reddit and report #240, Google TV Streamer: the box's video decoder froze
 * live TV on every channel, the software one played it). The stall watchdog can't see it: the clock still moves.
 */
class FrozenPictureWatch(private val limitMs: Long = 6_000, private val minFed: Long = limitMs / 500) {
    private var frames = -1L
    private var since = 0L
    private var position = 0L
    private var fed = 0L

    fun reset() { frames = -1L }

    /**
     * True when no new frame was shown for [limitMs] while playback moved on by about as much, and the decoder was given
     * pictures all that time ([framesFed]: video samples queued into it, at least [minFed] more).
     * Sedate box-fixes (P2): with no pictures going in (a stream that brings sound only after a failed or disturbed start,
     * a feed whose video stalled) the decoder is not frozen, and the software decoder would change nothing: that start
     * on the Streamer was put on the software decoder and dropped 16% of its frames.
     */
    fun onSample(nowMs: Long, playing: Boolean, framesShown: Long, positionMs: Long, framesFed: Long): Boolean {
        if (!playing || framesShown != frames || framesFed < fed) {
            frames = framesShown
            since = nowMs
            position = positionMs
            fed = framesFed
            return false
        }
        return nowMs - since >= limitMs && positionMs - position >= limitMs - 1_000 && framesFed - fed >= minFed
    }

    /**
     * Sedate box-fixes (P2): no new frame for [STARVED_MS] while the sound played on and hardly any pictures went into the
     * decoder: the video's way in stopped (seen on the Streamer after the network came back: the buffer grew to 16 s, the
     * picture stayed still for minutes, and Reload brought it back at once). Not the decoder's fault: the channel starts
     * again instead. Read after [onSample] in the same tick.
     */
    fun noPictures(nowMs: Long, positionMs: Long, framesFed: Long): Boolean =
        frames >= 0 && nowMs - since >= STARVED_MS && positionMs - position >= STARVED_MS - 1_000 && framesFed - fed < minFed

    companion object {
        const val STARVED_MS = 12_000L
    }
}

object StreamType {
    /** Picks the media type from the URL path; null lets ExoPlayer detect progressive formats (e.g. MPEG-TS). */
    fun mimeFromUrl(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") || path.endsWith(".m3u") -> MimeTypes.APPLICATION_M3U8
            path.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    /**
     * True for a live channel's link whose length the player should not believe (report #234): many servers give a live
     * stream a made-up length. Local files and links ending in a film container keep theirs, as seeking in them needs it.
     */
    fun lengthIsMadeUp(url: String): Boolean {
        if (url.substringBefore(':').lowercase() in LOCAL_SCHEMES) return false
        val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return name.substringAfterLast('.', "").lowercase() !in FILE_CONTAINERS
    }

    private val LOCAL_SCHEMES = setOf("file", "content", "asset", "android.resource")
    private val FILE_CONTAINERS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "3gp")

    /** True when the first bytes of a response are an HLS playlist (used when a URL has no extension). */
    fun looksLikeHls(firstBytes: ByteArray): Boolean =
        firstBytes.toString(Charsets.UTF_8).trimStart('﻿', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")
}

/**
 * Decides when to reconnect and when to give up, for stream errors and stalls alike. A stream that
 * stays open but never delivers data raises no error, so stalls spend the same retry budget —
 * otherwise the spinner would turn forever instead of showing the error card.
 */
class Reconnector(
    private val watchdog: StallWatchdog,
    private val schedule: (delayMs: Long, issue: PlaybackIssue) -> Unit,
    private val giveUp: (PlaybackIssue, detail: String?) -> Unit,
) {
    /** Reconnects spent on the current channel since it last played. */
    var attempt = 0
        private set
    private var waiting = false

    /** A stand-in link from another playlist: give up at its first failure until it has played once. */
    var quick = false

    /** A (re)connection was opened. */
    fun onStarted() {
        waiting = false
        watchdog.reset()
    }

    fun onPlaying() {
        attempt = 0
        quick = false
    }

    /** New channel or "Try again": full budget. */
    fun reset() {
        attempt = 0
        waiting = false
        quick = false
        watchdog.reset()
    }

    /** True when the stream was found stuck (it reconnects, or gives up when the retries are spent). */
    fun onSample(nowMs: Long, isPlaying: Boolean, isBuffering: Boolean, positionMs: Long): Boolean {
        if (waiting || !watchdog.onSample(nowMs, isPlaying, isBuffering, positionMs)) return false
        onIssue(PlaybackIssue.NO_CONNECTION, STALL_DETAIL)
        return true
    }

    /**
     * Sedate TV (live-speed, item 6): a live stall [LiveStall] says needs a new connection (no bytes for the allowance, or
     * waiting far too long). The same retry budget and schedule as a stall the watchdog found; false while one is pending.
     */
    fun onStall(): Boolean {
        if (waiting) return false
        watchdog.reset()
        onIssue(PlaybackIssue.NO_CONNECTION, STALL_DETAIL)
        return true
    }

    /**
     * [played]: the link played a moment ago. "Not found" then is a hiccup at the provider, not a dead channel: it gets the
     * full schedule (TOX3 report #70, playback "freezing" while the server answered 404 for a few seconds).
     */
    fun onIssue(issue: PlaybackIssue, detail: String?, played: Boolean = false) {
        val retry = if (played && issue == PlaybackIssue.CHANNEL_UNAVAILABLE) RetryPolicy() else issue.retry
        val delay = if (quick) null else retry.nextDelay(attempt)
        if (delay == null) {
            waiting = false
            giveUp(issue, detail)
            return
        }
        attempt++
        waiting = true
        schedule(delay, issue)
    }

    companion object {
        const val STALL_DETAIL = "No data from the stream"
    }
}

/**
 * "Tiviate keeps trying automatically", as the "Can't reach the stream" card says: while that card is on screen, the
 * card presses Try again by itself after these pauses. Each Try again runs the [Reconnector]'s 31 s schedule and may bring
 * the card back; the pauses keep growing for the same channel (a network that is down for long isn't hammered), and
 * start over when the channel plays or another one is tuned. Slow on purpose: one attempt every 5 minutes at most once
 * the first few have failed, which a provider never sees as a flood. After [maxTries] (pauses of 28 min 45 s in all, about
 * 33 min with the reconnects) it stops for that channel: a TV left on the card must not reconnect at 3 am and hold a
 * one-connection account all night. The card's own Try again button still works then.
 */
class KeepTrying(
    private val pausesMs: List<Long> = listOf(15_000, 30_000, 60_000, 120_000),
    private val thenMs: Long = 300_000,
    private val maxTries: Int = 9,
) {
    private var channel: String? = null
    private var tries = 0

    /** How long the card waits before its next Try again on [channel] (asking doesn't count as a try); null once it has tried enough. */
    fun pauseMs(channel: String): Long? {
        follow(channel)
        if (tries >= maxTries) return null
        return pausesMs.getOrElse(tries) { thenMs }
    }

    /** The card pressed Try again on [channel]. */
    fun tried(channel: String) {
        follow(channel)
        tries++
    }

    /** The channel played. */
    fun reset() {
        channel = null
        tries = 0
    }

    private fun follow(channel: String) {
        if (channel != this.channel) reset()
        this.channel = channel
    }

    companion object {
        /** Only the card that promises it: a busy account or a denied one would only be refused again. */
        fun applies(issue: PlaybackIssue?) = issue == PlaybackIssue.NO_CONNECTION
    }
}

/**
 * Some providers serve a channel in only one format. When a channel fails with a format or "not found"
 * kind of error, the same link in the other format (.ts <-> .m3u8) is tried once before the error shows.
 */
object StreamFallback {
    fun otherFormat(url: String): String? {
        val q = url.indexOf('?').let { if (it < 0) url.length else it }
        val path = url.substring(0, q)
        val rest = url.substring(q)
        return when {
            path.endsWith(".ts", ignoreCase = true) -> path.dropLast(3) + ".m3u8" + rest
            path.endsWith(".m3u8", ignoreCase = true) -> path.dropLast(5) + ".ts" + rest
            else -> null
        }
    }

    /** Busy accounts, denied access and a lost connection are not format problems: another format won't help. */
    fun worthTrying(issue: PlaybackIssue, alreadyTried: Boolean): Boolean = !alreadyTried && issue in setOf(
        PlaybackIssue.CHANNEL_UNAVAILABLE, PlaybackIssue.UNSUPPORTED_FORMAT, PlaybackIssue.UNKNOWN,
    )

    /**
     * An archive's next form (another link for the same programme) can be on another server: a "denied" or an
     * unreachable host from the first says nothing about it (GitHub #31). Only a busy account stays busy.
     */
    fun nextFormWorthTrying(issue: PlaybackIssue): Boolean = issue != PlaybackIssue.ACCOUNT_BUSY
}
