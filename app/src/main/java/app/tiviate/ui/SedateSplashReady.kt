package app.tiviate.ui

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.tiviate.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/*
 * Sedate TV (splash-ready): on a cold start the start animation stays up until the app behind it is ready, so it fades
 * onto a channel with a picture and a filled guide instead of onto a spinner. The channel and the guide start loading
 * at once behind it; the channel stays silent (volume 0, still playing) until the fade begins.
 */

/** What ended the start animation, as the event log says it. */
internal enum class SplashEnd(val word: String) {
    READY("ready"), MAXIMUM("maximum"), KEY("key"), ERROR("error"), DIALOG("dialog"), BACKGROUND("background"),
    NOT_APPLICABLE("not applicable"),
}

internal sealed interface SplashDecision {
    data object Keep : SplashDecision
    data class Fade(val end: SplashEnd) : SplashDecision
}

/** What the first screen will show: [picture] a channel starts playing, [guide] the guide opens. */
internal data class StartPlan(val screen: Screen, val picture: Boolean, val guide: Boolean)

/** The start animation's hold, as pure functions so it can be tested on the JVM. */
internal object SedateSplashPolicy {
    /** Never shorter than this, so it never flickers past (the animation's own length and a short rest). */
    const val MIN_MS = 2_500L
    /** Never longer than this: then it fades whatever is still loading, and the usual loading screens take over. */
    const val MAX_MS = 6_000L

    /**
     * Keep the animation up, or fade it now. [pictureReady] and [guideReady] are true when that part is not waited on.
     * [applicable]: false when the hold does not apply (it then fades at [MIN_MS], as it always did).
     * [failed]: the channel's error card is up. [dialog]: a dialog or prompt needs the viewer. [keyPressed]: a key
     * other than Home, volume or power was pressed during the hold.
     */
    fun decide(
        elapsedMs: Long, pictureReady: Boolean, guideReady: Boolean, applicable: Boolean,
        failed: Boolean = false, dialog: Boolean = false, keyPressed: Boolean = false,
    ): SplashDecision {
        val t = elapsedMs.coerceAtLeast(0L)
        if (applicable && dialog) return SplashDecision.Fade(SplashEnd.DIALOG)
        if (applicable && failed) return SplashDecision.Fade(SplashEnd.ERROR)
        if (t < MIN_MS) return SplashDecision.Keep
        return when {
            !applicable -> SplashDecision.Fade(SplashEnd.NOT_APPLICABLE)
            pictureReady && guideReady -> SplashDecision.Fade(SplashEnd.READY)
            keyPressed -> SplashDecision.Fade(SplashEnd.KEY)
            t >= MAX_MS -> SplashDecision.Fade(SplashEnd.MAXIMUM)
            else -> SplashDecision.Keep
        }
    }

    /**
     * What AppRoot's start will show, or null when there is nothing to wait for: a channel or title link opens its own
     * screen, and a phone's Live screen that waits for a tap. On a TV the guide plays nothing by itself at start.
     */
    fun plan(opening: Boolean, phoneLayout: Boolean, portrait: Boolean, startFullscreen: Boolean, guideScreen: Boolean, resumeOnPhone: Boolean): StartPlan? {
        if (opening) return null
        if (phoneLayout) {
            // The phone's Live screen (upright) plays only with these settings; held sideways the player opens and plays.
            val plays = !portrait || startFullscreen || resumeOnPhone
            return if (plays) StartPlan(Screen.Player, picture = true, guide = false) else null
        }
        val onGuide = !startFullscreen && guideScreen
        return if (onGuide) StartPlan(Screen.Guide, picture = false, guide = true) else StartPlan(Screen.Player, picture = true, guide = false)
    }

    /** What a key does during the hold. */
    enum class KeyEffect {
        /** Goes on to the app as always and leaves the hold alone (volume, power; Home never reaches the app). */
        PASS,
        /** Goes on to the app as always (Back), and ends the hold once the minimum is over, so its answer is seen. */
        PASS_AND_END,
        /** Kept from the screen behind, which can't be seen yet, and ends the hold once the minimum is over. */
        TAKE_AND_END,
    }

    fun keyEffect(keyCode: Int): KeyEffect = when (keyCode) {
        KeyEvent.KEYCODE_BACK -> KeyEffect.PASS_AND_END
        in PASS_KEYS -> KeyEffect.PASS
        else -> KeyEffect.TAKE_AND_END
    }

    private val PASS_KEYS = setOf(
        KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_SLEEP,
        KeyEvent.KEYCODE_WAKEUP, KeyEvent.KEYCODE_TV_POWER,
    )

    fun logLine(shownMs: Long, end: SplashEnd): String =
        "Start animation shown for ${String.format(Locale.US, "%.1f", shownMs.coerceAtLeast(0L) / 1000.0)} s, ended: ${end.word}"
}

/** Shared between AppRoot, the guide and the animation for one start. Main thread only. */
internal object SedateStartHold {
    /** Set by AppRoot once it has picked the first screen. */
    @Volatile var plan: StartPlan? = null
    /** Set by the guide once its first page of rows and their programmes are on screen. */
    @Volatile var guideReady = false
    /** True while the hold is on: keys are looked at (see [takeKey]). */
    @Volatile internal var holding = false
    @Volatile internal var keyPressed = false
    /** Keys whose press was taken: their release is taken too, so it never reaches the screen behind. */
    private val taken = HashSet<Int>()

    /** A new start (a fresh window, not one rebuilt). */
    fun newStart() {
        plan = null
        guideReady = false
        holding = false
        keyPressed = false
        taken.clear()
    }

    fun guideShown() { guideReady = true }

    /**
     * From the screens' key handler: true when the key is taken. Back, Home and volume go on as usual (Back also ends
     * the hold, so "Press Back again to exit" is seen). Any other key is kept from the screen behind, which can't be
     * seen yet, and ends the hold once the minimum is over.
     */
    fun takeKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP && taken.remove(code)) return true
        if (!holding) return false
        val effect = SedateSplashPolicy.keyEffect(code)
        if (effect == SedateSplashPolicy.KeyEffect.PASS) return false
        if (event.action == KeyEvent.ACTION_DOWN) keyPressed = true
        if (effect == SedateSplashPolicy.KeyEffect.PASS_AND_END) return false
        if (event.action == KeyEvent.ACTION_DOWN) taken += code
        return true
    }
}

/** The main player's volume while the start animation covers it. Main thread only. */
internal object SplashMute {
    /** The viewer's volume before the splash silenced it; null when the splash is not holding it. */
    private var saved: Float? = null
    private var guard: kotlinx.coroutines.Job? = null

    val muted: Boolean get() = saved != null

    /** Volume 0 (the channel goes on playing); again on every call, in case the player was rebuilt meanwhile. */
    fun hold(player: PlayerController, scope: kotlinx.coroutines.CoroutineScope) {
        if (saved == null) {
            saved = player.mainVolume()?.takeIf { it > 0f } ?: 1f
            // Whatever happens to the animation, the sound comes back.
            guard = scope.launch { delay(SedateSplashPolicy.MAX_MS + 1_000L); withContext(Dispatchers.Main) { release(player) } }
        }
        player.setMainVolume(0f)
    }

    fun release(player: PlayerController) {
        val volume = saved ?: return
        saved = null
        guard?.cancel(); guard = null
        player.setMainVolume(volume)
    }
}

/**
 * Whether the start animation is up. On a cold start with Animations on, it is held for the first picture and the
 * guide (see [SedateSplashPolicy]); otherwise, as before: while the first screen loads and until it has played once.
 */
@Composable
internal fun sedateSplashVisible(screen: Screen, dialogOpen: Boolean): Boolean {
    val graph = LocalGraph.current
    val animations = app.tiviate.ui.theme.ThemeState.animations
    val start = remember { SystemClock.uptimeMillis() }
    // A window rebuilt (it is rare: the activity handles its own configuration changes) is not a cold start.
    val firstWindow = rememberSaveable { mutableStateOf(true) }
    val coldStart = remember { firstWindow.value.also { if (it) SedateStartHold.newStart() } }
    SideEffect { firstWindow.value = false }
    val holdMode = remember { coldStart && animations } // fixed for this window: Animations changed later does not bring it back
    val loading = screen == Screen.Loading

    var played by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf<SplashEnd?>(null) }
    val currentScreen by rememberUpdatedState(screen)
    val dialog by rememberUpdatedState(dialogOpen)

    fun end(why: SplashEnd) {
        if (ended != null) return
        ended = why
        SedateStartHold.holding = false
        app.tiviate.data.EventLog.note("Start", SedateSplashPolicy.logLine(SystemClock.uptimeMillis() - start, why))
        SplashMute.release(graph.player) // after the line: a test reading the log knows the sound was still held before it
    }

    if (!holdMode) {
        // As before: the animation plays once to its end, then fades when the first screen is ready.
        LaunchedEffect(Unit) { delay(SedateSplashMotion.holdMs(animations)); played = true }
        val visible = SedateSplashMotion.over(sedate = true, loading = loading, played = played)
        LaunchedEffect(visible) { if (!visible) end(SplashEnd.NOT_APPLICABLE) }
        return visible
    }

    LaunchedEffect(Unit) {
        try {
            while (ended == null) {
                val s = currentScreen
                if (s != Screen.Loading) {
                    val plan = SedateStartHold.plan
                    val applicable = plan != null && (plan.picture || plan.guide) && s == plan.screen
                    val waitPicture = applicable && plan.picture
                    if (waitPicture) SplashMute.hold(graph.player, graph.appScope) else SplashMute.release(graph.player)
                    SedateStartHold.holding = applicable
                    val decision = SedateSplashPolicy.decide(
                        elapsedMs = SystemClock.uptimeMillis() - start,
                        pictureReady = !waitPicture || graph.player.firstPictureShown(),
                        guideReady = !(applicable && plan.guide) || SedateStartHold.guideReady,
                        applicable = applicable,
                        failed = waitPicture && graph.player.startFailed(),
                        dialog = dialog,
                        keyPressed = SedateStartHold.keyPressed,
                    )
                    if (decision is SplashDecision.Fade) end(decision.end)
                }
                if (ended == null) delay(POLL_MS)
            }
        } finally {
            // Cancelled (the window closed) or failed: never leave the channel silent.
            SedateStartHold.holding = false
            SplashMute.release(graph.player)
        }
    }
    // Home, standby or another app: the hold is over, and the sound with it.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { end(SplashEnd.BACKGROUND) }
    DisposableEffect(Unit) { onDispose { SedateStartHold.holding = false; SplashMute.release(graph.player) } }
    return loading || ended == null
}

/** How often the hold looks at the player and the guide: often enough that a rebuilt player is silenced before it sounds. */
private const val POLL_MS = 40L
