package app.tiviate.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.testTag
import app.tiviate.ui.theme.ThemeState
import kotlin.math.cos
import kotlin.math.hypot

/**
 * Sedate TV's start animation (gradle -Psedate only), drawn from the banner's own shapes (sedate-tv-banner.svg, 320 x 180
 * units): a full moon fades in, a shadow slides over it and leaves a crescent, the play triangle pops in, "TV" draws
 * itself, and then the triangle pulses slowly. AppRoot shows it only while the first screen is still loading, so it
 * never holds the app back: when loading is done the channel comes straight away, wherever the animation is.
 * "Animations" off in Settings shows the finished logo, still.
 */
/**
 * Over the first screen: the animation plays once to its end even when the first screen is ready sooner (on a fast
 * box that is at once), then fades away. With "Animations" off it is gone the moment the first screen is ready.
 */
@Composable
internal fun SedateSplashOver(screen: Screen) {
    if (!app.tiviate.BuildConfig.SEDATE) return
    val played = remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(SedateSplashMotion.holdMs(ThemeState.animations)); played.value = true }
    androidx.compose.animation.AnimatedVisibility(
        visible = SedateSplashMotion.over(sedate = true, loading = screen == Screen.Loading, played = played.value),
        enter = androidx.compose.animation.EnterTransition.None,
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(if (ThemeState.animations) 300 else 0)),
    ) { SedateSplash() }
}

@Composable
internal fun SedateSplash() {
    val animations = ThemeState.animations
    val elapsed = remember { mutableLongStateOf(0L) }
    if (animations) {
        LaunchedEffect(Unit) {
            val start = withFrameMillis { it }
            while (true) withFrameMillis { elapsed.longValue = it - start }
        }
    }
    Box(Modifier.fillMaxSize().background(SedateSplashMotion.Night).testTag("sedate_splash"), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxWidth(0.5f).aspectRatio(320f / 180f)) {
            // Read here, in the draw phase: each frame redraws the canvas without recomposing anything.
            val f = SedateSplashMotion.frame(elapsed.longValue, animations)
            val k = size.width / SedateSplashMotion.WIDTH
            withTransform({ scale(k, k, pivot = Offset.Zero) }) {
                val m = SedateSplashMotion
                val moonCentre = Offset(m.MOON_X, m.CY)
                drawCircle(m.Amber.copy(alpha = f.moon), m.MOON_R, moonCentre)
                if (f.shadow > 0f) {
                    val moon = Path().apply { addOval(androidx.compose.ui.geometry.Rect(moonCentre, m.MOON_R)) }
                    clipPath(moon) { drawCircle(m.Night, m.SHADOW_R, Offset(m.shadowX(f.shadow), m.CY)) }
                }
                if (f.triangle > 0f) {
                    val s = f.triangle * (1f + f.pulse * m.PULSE_GROWTH)
                    val (cx, cy) = m.TRIANGLE_CENTRE
                    val path = Path().apply {
                        m.TRIANGLE.forEachIndexed { i, (x, y) ->
                            val px = cx + (x - cx) * s
                            val py = cy + (y - cy) * s
                            if (i == 0) moveTo(px, py) else lineTo(px, py)
                        }
                        close()
                    }
                    drawPath(path, m.Amber)
                    drawPath(path, m.Amber, style = Stroke(width = m.TRIANGLE_STROKE * s, join = StrokeJoin.Round))
                }
                for (seg in m.tvSegments(f.tv)) {
                    drawLine(Color.White, Offset(seg[0], seg[1]), Offset(seg[2], seg[3]), strokeWidth = m.TV_STROKE, cap = StrokeCap.Round)
                }
            }
        }
    }
}

/** The splash's timing and shapes, apart from drawing so they can be tested on the JVM. */
internal object SedateSplashMotion {
    val Night = Color(0xFF10131F)
    val Amber = Color(0xFFF5B841)

    const val MOON_MS = 450L
    const val SHADOW_MS = 600L
    const val TRIANGLE_MS = 350L
    const val TV_MS = 700L
    /** The intro; after it the triangle pulses, one slow breath per [PULSE_MS]. */
    const val INTRO_MS = MOON_MS + SHADOW_MS + TRIANGLE_MS + TV_MS
    const val PULSE_MS = 1_600L
    const val PULSE_GROWTH = 0.08f

    // The banner's shapes, in its 320 x 180 units.
    const val WIDTH = 320f
    const val CY = 90f
    const val MOON_X = 94.308f
    const val MOON_R = 34f
    const val SHADOW_R = 26.52f
    private const val SHADOW_END_X = 106.548f
    /** The shadow starts just clear of the moon's right edge, then slides left onto it. */
    private const val SHADOW_START_X = MOON_X + MOON_R + SHADOW_R + 1f
    val TRIANGLE = listOf(118.108f to 90f, 100.768f to 79.989f, 100.768f to 100.011f)
    val TRIANGLE_CENTRE = (118.108f + 100.768f * 2) / 3 to 90f
    const val TRIANGLE_STROKE = 4.046f
    const val TV_STROKE = 5f
    /** "T" (bar, stem) then "V", each a polyline drawn in this order. */
    val TV = listOf(
        listOf(148.308f to 59.4f, 194.208f to 59.4f),
        listOf(171.258f to 59.4f, 171.258f to 120.6f),
        listOf(207.672f to 59.4f, 233.682f to 120.6f, 259.692f to 59.4f),
    )

    /** How far along each part is (0 to 1), and the pulse (0 to 1, back and forth) once the intro is over. */
    data class Frame(val moon: Float, val shadow: Float, val triangle: Float, val tv: Float, val pulse: Float)

    val STILL = Frame(1f, 1f, 1f, 1f, 0f)

    /** Only Sedate TV, and only while the first screen loads: the moment it is ready, the splash is gone. */
    fun shows(sedate: Boolean, screen: Screen): Boolean = sedate && screen == Screen.Loading

    /** How long the animation is kept up after the start: its whole intro and a short rest, or not at all when still. */
    fun holdMs(animations: Boolean): Long = if (animations) INTRO_MS + 400L else 0L

    /** Drawn over the screens while the first one loads, and until the animation has played once. */
    fun over(sedate: Boolean, loading: Boolean, played: Boolean): Boolean = sedate && (loading || !played)

    fun frame(elapsedMs: Long, animations: Boolean): Frame {
        if (!animations) return STILL
        val t = elapsedMs.coerceAtLeast(0L)
        fun part(from: Long, length: Long) = ((t - from).toFloat() / length).coerceIn(0f, 1f)
        val pulse = if (t <= INTRO_MS) 0f else ((1 - cos(2 * Math.PI * (t - INTRO_MS) / PULSE_MS)) / 2).toFloat()
        return Frame(
            moon = easeOut(part(0, MOON_MS)),
            shadow = easeInOut(part(MOON_MS, SHADOW_MS)),
            triangle = pop(part(MOON_MS + SHADOW_MS, TRIANGLE_MS)),
            tv = part(MOON_MS + SHADOW_MS + TRIANGLE_MS, TV_MS),
            pulse = pulse,
        )
    }

    fun shadowX(progress: Float): Float = SHADOW_START_X + (SHADOW_END_X - SHADOW_START_X) * progress

    /** The part of "TV" drawn at [progress] (0 to 1, at an even pace along the strokes), as x1, y1, x2, y2 lines. */
    fun tvSegments(progress: Float): List<FloatArray> {
        val lines = TV.flatMap { it.zipWithNext() }
        val total = lines.sumOf { (a, b) -> hypot(b.first - a.first, b.second - a.second).toDouble() }.toFloat()
        var left = progress.coerceIn(0f, 1f) * total
        val out = mutableListOf<FloatArray>()
        for ((a, b) in lines) {
            if (left <= 0f) break
            val length = hypot(b.first - a.first, b.second - a.second)
            val k = (left / length).coerceAtMost(1f)
            out += floatArrayOf(a.first, a.second, a.first + (b.first - a.first) * k, a.second + (b.second - a.second) * k)
            left -= length
        }
        return out
    }

    private fun easeOut(x: Float) = 1 - (1 - x) * (1 - x)
    private fun easeInOut(x: Float) = if (x < 0.5f) 2 * x * x else 1 - 2 * (1 - x) * (1 - x)

    /** Grows past full size a little and settles back: a pop, with no glow. 0 at the start, exactly 1 at the end. */
    private fun pop(x: Float): Float {
        if (x <= 0f) return 0f
        val c1 = 1.70158f
        val y = x - 1
        return 1 + (c1 + 1) * y * y * y + c1 * y * y
    }
}
