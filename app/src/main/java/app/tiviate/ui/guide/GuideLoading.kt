package app.tiviate.ui.guide

/*
 * Sedate TV: which guide rows load their programmes, and when. Pure Kotlin, unit-tested in GuideLoadingTest; the view
 * model runs the queue and the grid draws a row by its [StripLook].
 */

/**
 * The rows whose programmes the guide wants, most wanted first: the rows on screen ([first] and the [shown] after it),
 * then [ahead] rows in the direction of travel ([direction] > 0 is down) and [behind] the other way, within [total].
 * While [flyingFast] none: a row passes in a fraction of a second, and programmes popping in just as it leaves would
 * only flicker; the rows load when the hold slows down or lets go.
 */
fun loadRows(first: Int, shown: Int, total: Int, direction: Int, ahead: Int, behind: Int, flyingFast: Boolean): List<Int> {
    if (total <= 0 || shown <= 0 || flyingFast) return emptyList()
    val top = first.coerceIn(0, total - 1)
    val bottom = (top + shown - 1).coerceAtMost(total - 1)
    val out = ArrayList<Int>(shown + ahead + behind)
    for (r in top..bottom) out += r
    val down = if (direction < 0) behind else ahead
    val up = if (direction < 0) ahead else behind
    val below = (bottom + 1..minOf(total - 1, bottom + down))
    val above = (top - 1 downTo maxOf(0, top - up))
    if (direction < 0) { out += above; out += below } else { out += below; out += above }
    return out
}

/**
 * The programme loads for the guide rows, one batch at a time. [want] replaces whatever was waiting: rows that flew past
 * before their turn are never queried. [next] gives one batched query for the rows still needed; [done] records what it
 * covered. At most [capacity] rows stay loaded; the ones wanted least recently go first ([done] returns them).
 */
class GuideLoadQueue(
    private val capacity: Int = 400,
    private val maxBatch: Int = 48,
    private val beforeMs: Long = 2 * HOUR,
    private val afterMs: Long = 4 * HOUR,
) {
    data class Batch(val refs: List<String>, val fromMs: Long, val toMs: Long)

    private data class Wanted(val refs: List<String>, val fromMs: Long, val toMs: Long, val urgent: Int, val minBatch: Int)

    /** Loaded rows and the time each covers, least recently wanted first. */
    private val covered = LinkedHashMap<String, LongArray>(64, 0.75f, true)
    private val inFlight = HashMap<String, LongArray>()
    private var pending: Wanted? = null
    private var latest: Set<String> = emptySet()

    val size: Int get() = covered.size

    fun isCovered(ref: String, fromMs: Long, toMs: Long): Boolean = covered[ref].covers(fromMs, toMs)

    /**
     * The rows wanted now, most wanted first. The first [urgent] are on screen: one of them missing is queried at once.
     * Rows further ahead wait until [minBatch] of them are missing, then load together (one query a page, not one a press).
     */
    fun want(refs: List<String>, fromMs: Long, toMs: Long, urgent: Int = refs.size, minBatch: Int = 1) {
        val distinct = refs.distinct()
        latest = distinct.toHashSet()
        for (r in distinct) covered[r] // a read moves the row to the most recently wanted end
        pending = Wanted(distinct, fromMs, toMs, urgent, minBatch)
    }

    /** The next query to run, or null when everything wanted is loaded or on its way. */
    fun next(): Batch? {
        val w = pending ?: return null
        fun missing(r: String) = !covered[r].covers(w.fromMs, w.toMs) && !inFlight[r].covers(w.fromMs, w.toMs)
        val need = w.refs.filter(::missing)
        if (need.isEmpty()) { pending = null; return null }
        if (need.size < w.minBatch && w.refs.take(w.urgent).none(::missing)) { pending = null; return null }
        if (need.size <= maxBatch) pending = null // otherwise the rest goes in the next batch
        val batch = Batch(need.take(maxBatch), w.fromMs - beforeMs, w.toMs + afterMs)
        val range = longArrayOf(batch.fromMs, batch.toMs)
        for (r in batch.refs) inFlight[r] = range
        return batch
    }

    /** [batch] came back. Returns the rows dropped to stay within [capacity] (never one that is wanted now). */
    fun done(batch: Batch): List<String> {
        val range = longArrayOf(batch.fromMs, batch.toMs)
        for (r in batch.refs) { inFlight.remove(r); covered[r] = range }
        if (covered.size <= capacity) return emptyList()
        val dropped = ArrayList<String>()
        val it = covered.keys.iterator()
        while (covered.size - dropped.size > capacity && it.hasNext()) {
            val r = it.next()
            if (r !in latest) dropped += r
        }
        for (r in dropped) covered.remove(r)
        return dropped
    }

    /** [batch] failed: its rows may be asked for again. */
    fun failed(batch: Batch) { for (r in batch.refs) inFlight.remove(r) }

    /** The loaded rows by the time they cover, for reloading them in place when the guide is refreshed. */
    fun loadedByRange(): Map<Pair<Long, Long>, List<String>> = covered.entries.groupBy({ it.value[0] to it.value[1] }, { it.key })

    fun clear() {
        covered.clear(); inFlight.clear(); pending = null; latest = emptySet()
    }

    private fun LongArray?.covers(fromMs: Long, toMs: Long) = this != null && this[0] <= fromMs && this[1] >= toMs

    private companion object {
        const val HOUR = 3_600_000L
    }
}

/** What a guide row's strip shows. */
enum class StripLook {
    /** Its programmes are not here yet: calm placeholder blocks in the row's shape, never "No information". */
    LOADING,
    /** Known to have nothing in view and no archive: one quiet "No guide" row. */
    NO_GUIDE,
    /** Its programmes, with "No information" only in real gaps. */
    PROGRAMMES,
}

/**
 * [channelKnown]: the channel's row has arrived from the database (a row still paging in is loading too);
 * [loaded]: its programmes have been read (a channel without a guide link has nothing to read, so counts as loaded);
 * [inView]: any programme is in view; [archive]: the channel has catch-up; [onNow]: the focus is not off in time on this row.
 */
fun stripLook(channelKnown: Boolean, loaded: Boolean, inView: Boolean, archive: Boolean, onNow: Boolean): StripLook = when {
    !channelKnown || !loaded -> StripLook.LOADING
    !inView && !archive && onNow -> StripLook.NO_GUIDE
    else -> StripLook.PROGRAMMES
}

/**
 * The placeholder blocks of a loading row, as (start, width) parts of the strip: they fill it end to end, each at least
 * [minPart] wide, and the same [seed] (the channel) always gives the same blocks, so a row never reshuffles while it waits.
 */
fun placeholderBlocks(seed: Long, minPart: Float = 0.16f): List<Pair<Float, Float>> {
    var x = seed * 6364136223846793005L + 1442695040888963407L
    fun nextFraction(): Float {
        x = x * 6364136223846793005L + 1442695040888963407L
        return ((x ushr 33) and 0xFFFF).toFloat() / 0xFFFF
    }
    val out = ArrayList<Pair<Float, Float>>(4)
    var start = 0f
    while (start < 1f) {
        val left = 1f - start
        var w = minPart + nextFraction() * 0.34f
        if (left - w < minPart) w = left // no sliver at the end
        out += start to w
        start += w
    }
    return out
}
