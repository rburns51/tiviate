package app.tiviate.ui.player

import android.app.Activity
import android.os.Build
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.tiviate.data.RefreshRateMatch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Sedate TV (live-speed, item 5): which display mode suits a channel's frame rate, as pure rules ([FrameRateMatchTest]).
 * Frame rates come in families: 23.976/24, 25/50, 29.97/59.94 and 30/60. A screen already running at a whole multiple of
 * the channel's rate is left alone; a screen with one refresh rate at its resolution is never asked.
 */
object FrameRateMatch {
    /** Quick surfing never switches the screen: a channel's rate must hold this long first. */
    const val SETTLE_MS = 2_000L
    private val STANDARD = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)

    sealed interface Decision {
        data class Nothing(val why: String) : Decision
        /** Ask through the video's surface, only if the screen can switch without blanking. */
        data class Seamless(val fps: Float, val mode: DisplayModeInfo) : Decision
        /** Ask the window for [mode] (the screen may blank while it switches). */
        data class Switch(val mode: DisplayModeInfo) : Decision
    }

    /** The standard rate a measured or stated one is (within 2 %), or null for anything else. */
    fun standardRate(fps: Float?): Float? {
        if (fps == null || fps <= 1f) return null
        val nearest = STANDARD.minByOrNull { abs(it - fps) / it } ?: return null
        return nearest.takeIf { abs(it - fps) / it <= 0.02f }
    }

    /** [refresh] is a whole multiple of [fps] (23.976 on a 24 Hz screen counts, as does 59.94 on 60). */
    fun suits(refresh: Float, fps: Float): Boolean {
        val ratio = refresh / fps
        val n = ratio.roundToInt()
        return n >= 1 && abs(ratio - n) / n < 0.002f
    }

    /** The mode to ask for, or null when the screen is fine as it is or has nothing better. */
    fun pick(modes: List<DisplayModeInfo>, current: DisplayModeInfo, fps: Float?): DisplayModeInfo? {
        val rate = standardRate(fps) ?: return null
        val sameSize = modes.filter { it.width == current.width && it.height == current.height }
        if (sameSize.map { (it.refreshRate * 100).roundToInt() }.distinct().size <= 1) return null
        if (suits(current.refreshRate, rate)) return null
        return sameSize.filter { suits(it.refreshRate, rate) }
            .minWithOrNull(compareBy<DisplayModeInfo>({ exactness(it.refreshRate, rate) > 0.0005f }, { -it.refreshRate }))
    }

    private fun exactness(refresh: Float, fps: Float): Float = (refresh / fps).let { abs(it - it.roundToInt()) }

    fun decide(
        setting: RefreshRateMatch, sdk: Int, hasSurface: Boolean, fullScreen: Boolean,
        modes: List<DisplayModeInfo>, current: DisplayModeInfo, fps: Float?,
    ): Decision {
        if (setting == RefreshRateMatch.OFF) return Decision.Nothing("off")
        if (!fullScreen) return Decision.Nothing("not full screen")
        val rate = standardRate(fps) ?: return Decision.Nothing("frame rate not known")
        if (modes.filter { it.width == current.width && it.height == current.height }.map { (it.refreshRate * 100).roundToInt() }.distinct().size <= 1) {
            return Decision.Nothing("the screen has one refresh rate")
        }
        val target = pick(modes, current, rate) ?: return Decision.Nothing("the screen already suits it")
        return when (setting) {
            RefreshRateMatch.ALWAYS -> Decision.Switch(target)
            else -> when {
                sdk < Build.VERSION_CODES.R -> Decision.Nothing("only when seamless needs Android 11")
                !hasSurface -> Decision.Nothing("only when seamless needs the standard video view")
                else -> Decision.Seamless(rate, target)
            }
        }
    }
}

/** What this screen asked for, so it can be undone when the player is left. */
private class RefreshRateHold {
    var originalModeId: Int? = null
    var surface: Surface? = null

    fun switchWindow(activity: Activity, modeId: Int) {
        clearSurface()
        val attrs = activity.window.attributes
        if (originalModeId == null) originalModeId = attrs.preferredDisplayModeId
        if (attrs.preferredDisplayModeId == modeId) return
        attrs.preferredDisplayModeId = modeId
        activity.window.attributes = attrs
    }

    fun askSurface(activity: Activity, s: Surface, fps: Float) {
        restoreWindow(activity)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) s.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            else s.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            surface = s
        }
    }

    fun restore(activity: Activity): Boolean = (restoreWindow(activity) or clearSurface())

    private fun restoreWindow(activity: Activity): Boolean {
        val original = originalModeId ?: return false
        originalModeId = null
        val attrs = activity.window.attributes
        if (attrs.preferredDisplayModeId != original) {
            attrs.preferredDisplayModeId = original
            activity.window.attributes = attrs
        }
        return true
    }

    private fun clearSurface(): Boolean {
        val s = surface ?: return false
        surface = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && s.isValid) runCatching { s.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
        return true
    }
}

/**
 * Asks the screen for the channel's refresh rate once it has played [FrameRateMatch.SETTLE_MS] at full screen, as
 * [setting] allows, and puts the screen back as it was when the player is left. Not in the guide's small picture or
 * multi-view (they never show this player screen at full size), and not while the channel list shows the video small.
 */
@Composable
fun RefreshRateMatcher(setting: RefreshRateMatch, channelKey: String?, frameRate: Float?, fullScreen: Boolean, surface: () -> Surface?) {
    val activity = LocalContext.current as? Activity ?: return
    val hold = remember { RefreshRateHold() }
    LaunchedEffect(setting, channelKey, frameRate, fullScreen) {
        if (setting == RefreshRateMatch.OFF) {
            if (hold.restore(activity)) app.tiviate.data.EventLog.note("Player", "Refresh rate: the screen's own mode is back")
            return@LaunchedEffect
        }
        // Not full screen or not known yet: whatever was asked for stays (no switching back and forth).
        if (!fullScreen || channelKey == null || frameRate == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return@LaunchedEffect
        delay(FrameRateMatch.SETTLE_MS)
        @Suppress("DEPRECATION")
        val display = activity.windowManager.defaultDisplay
        val modes = display.supportedModes.map { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val current = display.mode.let { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val s = surface()
        val decision = FrameRateMatch.decide(setting, Build.VERSION.SDK_INT, s != null, fullScreen, modes, current, frameRate)
        fun hz(f: Float) = String.format(java.util.Locale.ROOT, "%.2f", f)
        val about = "video ${hz(frameRate)} fps, screen ${hz(current.refreshRate)} Hz at ${current.width}×${current.height}"
        when (decision) {
            is FrameRateMatch.Decision.Nothing -> app.tiviate.data.EventLog.note("Player", "Refresh rate: no change ($about: ${decision.why})")
            is FrameRateMatch.Decision.Seamless -> {
                hold.askSurface(activity, s ?: return@LaunchedEffect, decision.fps)
                app.tiviate.data.EventLog.note("Player", "Refresh rate: display mode requested, ${hz(decision.mode.refreshRate)} Hz only if seamless ($about)")
            }
            is FrameRateMatch.Decision.Switch -> {
                hold.switchWindow(activity, decision.mode.id)
                app.tiviate.data.EventLog.note("Player", "Refresh rate: display mode requested, ${hz(decision.mode.refreshRate)} Hz ($about)")
            }
        }
    }
    DisposableEffect(activity) {
        onDispose { if (hold.restore(activity)) app.tiviate.data.EventLog.note("Player", "Refresh rate: the screen's own mode is back") }
    }
}
