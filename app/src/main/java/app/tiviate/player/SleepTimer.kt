package app.tiviate.player

import android.os.SystemClock

/**
 * "Stop watching in N minutes": playback stops and the app leaves when it is due. It counts time since boot,
 * not the date: a box that sets its clock after start-up would otherwise fire it at once or hold it off.
 */
class SleepTimer(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var endAt: Long? = null

    fun start(minutes: Int) {
        endAt = clock() + minutes * 60_000L
    }

    fun cancel() {
        endAt = null
    }

    /** Null when the timer is off. */
    fun remainingMs(): Long? = endAt?.let { (it - clock()).coerceAtLeast(0) }

    /** Whole minutes left, rounded up (shows "1 min" until it fires). */
    fun minutesLeft(): Int? = remainingMs()?.let { ((it + 59_999) / 60_000).toInt() }

    fun isDue(): Boolean = endAt?.let { clock() >= it } ?: false
}
