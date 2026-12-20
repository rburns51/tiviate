package app.tiviate.ui.guide

import android.os.SystemClock
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sedate TV: counters for the guide benchmark (androidTest GuideScrollBench). Off unless a test turns it on; while
 * off every call is one boolean check. Counts compositions of the guide screen, its rows and tiles, the programme
 * queries the guide makes, and how long a row waits for its programmes after it scrolls in.
 */
object GuideProbe {
    @Volatile var on = false

    val screen = AtomicInteger()
    val rows = AtomicInteger()
    val tiles = AtomicInteger()
    val queries = AtomicInteger()
    val queriedRows = AtomicInteger()

    /** The row the guide's focus is on, as the key handling left it. */
    @Volatile var focusRow = 0

    /** When the focused row was last drawn with its programmes (uptime ms). */
    @Volatile var focusLoadedAt = 0L

    /** Sedate TV (ui-fix): the first and last rows wholly on screen, as last laid out. */
    @Volatile var shownFirst = -1
    @Volatile var shownLast = -1

    fun shown(first: Int, last: Int) { shownFirst = first; shownLast = last }

    private val waiting = ConcurrentHashMap<String, Long>()
    private val seen = ConcurrentHashMap.newKeySet<String>()

    /** Milliseconds from a row's first drawing without its programmes to its first drawing with them. */
    val latencies: MutableList<Long> = Collections.synchronizedList(ArrayList())

    /** Rows that were drawn without their programmes at least once. */
    val placeholderRows = AtomicInteger()

    fun reset() {
        screen.set(0); rows.set(0); tiles.set(0); queries.set(0); queriedRows.set(0)
        waiting.clear(); seen.clear(); latencies.clear(); placeholderRows.set(0); focusLoadedAt = 0L
    }

    fun screen() { if (on) screen.incrementAndGet() }

    fun tile() { if (on) tiles.incrementAndGet() }

    fun query(rowCount: Int) {
        if (!on) return
        queries.incrementAndGet()
        queriedRows.addAndGet(rowCount)
    }

    /** A guide row was composed: [ref] its guide link, [loaded] whether its programmes were there, [focused] the focus row. */
    fun row(ref: String?, loaded: Boolean, focused: Boolean) {
        if (!on) return
        rows.incrementAndGet()
        if (ref == null) return
        val now = SystemClock.uptimeMillis()
        if (!loaded) {
            if (waiting.putIfAbsent(ref, now) == null && seen.add(ref)) placeholderRows.incrementAndGet()
        } else {
            waiting.remove(ref)?.let { latencies += now - it }
            if (focused) focusLoadedAt = now
        }
    }
}
