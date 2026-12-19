package app.tiviate.ui.guide

import java.text.NumberFormat
import java.util.Locale

/*
 * Sedate TV: Settings → TV guide → hours across the guide. The pixel and time maths for the TV guide's strip, pure Kotlin
 * and unit-tested in GuideSpanTest. Tiles (blockPlace), the now line and the ruler all scale by the same window.
 */

/** The choices, in minutes. */
val TV_GUIDE_SPANS = listOf(90, 120, 180, 240)

/** Two hours: what the TV guide always showed. */
const val DEFAULT_TV_GUIDE_MINUTES = 120

private const val MINUTE = 60_000L
private const val HOUR = 60 * MINUTE

/** The time across the strip; a value that isn't one of the choices (an old or damaged setting) is the default. */
fun tvGuideWindowMs(minutes: Int): Long = (if (minutes in TV_GUIDE_SPANS) minutes else DEFAULT_TV_GUIDE_MINUTES) * MINUTE

/** Settings: the next choice, round again after the last. */
fun nextTvGuideSpan(current: Int): Int = TV_GUIDE_SPANS.getOrNull(TV_GUIDE_SPANS.indexOf(current) + 1) ?: TV_GUIDE_SPANS.first()

/** The hours as the viewer's language writes them: "1.5", "1,5", "2". */
fun spanHours(minutes: Int, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }.format(minutes / 60.0)

/** Where [timeMs] falls on a strip [stripPx] wide that shows [windowMs] from [viewStartMs]. */
fun timeToX(timeMs: Long, viewStartMs: Long, windowMs: Long, stripPx: Float): Float =
    (timeMs - viewStartMs).toFloat() / windowMs * stripPx

/** The time under [x] on the strip (left of it counts as its start). */
fun xToTime(x: Float, viewStartMs: Long, windowMs: Long, stripPx: Float): Long =
    viewStartMs + (x.coerceAtLeast(0f) / stripPx * windowMs).toLong()

/** Room one ruler label needs at the usual text size, with the gap after it ("10:30 PM" at caption size). */
private const val RULER_LABEL_DP = 72f

/**
 * The time between the ruler's labels: every [slotMs] (half hour) while a label fits between two, else every hour, two
 * hours and so on, so the labels stay evenly spaced on whole half hours whatever the span, the strip's width (the menus
 * open narrow it) and the text size ([fontScale]). Never more than the window.
 */
fun rulerStepMs(windowMs: Long, stripDp: Float, fontScale: Float, slotMs: Long): Long {
    val need = RULER_LABEL_DP * fontScale.coerceAtLeast(0.5f)
    val whole = maxOf(slotMs, windowMs / slotMs * slotMs)
    val steps = listOf(1, 2, 4, 6, 8).map { it * slotMs }.filter { it < whole } + whole
    return steps.firstOrNull { it.toFloat() / windowMs * stripDp >= need } ?: steps.last()
}

/** Fast forward and rewind page by about one screen: the span in whole hours, at least one. */
fun pageHours(windowMs: Long): Int = (windowMs / HOUR).toInt().coerceAtLeast(1)
