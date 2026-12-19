package app.tiviate.ui.player

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import app.tiviate.player.PlayerController
import app.tiviate.player.StillWatchingLive
import app.tiviate.ui.t
import app.tiviate.ui.tf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** "Still watching?" on live TV (see [StillWatchingLive]): what shows, and the key that answered it. */
@Stable
internal class StillWatchingLiveState {
    /** Seconds left on the question; null while it is not showing. */
    var secondsLeft by mutableStateOf<Int?>(null)

    /** The key that answered: its repeats and its release are kept from the screen behind (a plain field, no redraw). */
    private var answerKey: Int? = null

    /** For the screens' own key handling: true while the rest of the answering key arrives. */
    fun swallow(e: KeyEvent): Boolean {
        if (e.keyCode != answerKey) return false
        if (e.action == KeyEvent.ACTION_UP) answerKey = null
        return true
    }

    /** Any key answers on its release, so its press and release both stay with the question. */
    fun onKey(e: KeyEvent, answer: () -> Unit): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN) answerKey = e.keyCode
        else if (e.action == KeyEvent.ACTION_UP) { answerKey = null; answer() }
        return true
    }
}

/**
 * Counts the idle time while [counting] (a live channel in view) and the setting is on: no timer at all otherwise.
 * Sleeps until the question is due, then ticks only while it shows.
 */
@Composable
internal fun rememberStillWatchingLive(player: PlayerController, hours: Int, counting: Boolean): StillWatchingLiveState {
    val state = remember { StillWatchingLiveState() }
    LaunchedEffect(hours, counting) {
        state.secondsLeft = null
        if (hours <= 0 || !counting) return@LaunchedEffect
        // Starting to watch (or coming back from picture-in-picture) is a fresh start, not hours of idling.
        val startedAt = StillWatchingLive.now()
        var askedAt: Long? = null
        while (true) {
            val now = StillWatchingLive.now()
            val last = maxOf(StillWatchingLive.lastInputMs, startedAt)
            when (StillWatchingLive.step(hours, true, last, now, askedAt, open = state.secondsLeft != null)) {
                StillWatchingLive.Step.IDLE -> {
                    askedAt = null
                    state.secondsLeft = null
                    delay(StillWatchingLive.waitMs(hours, last, now))
                }
                StillWatchingLive.Step.ASK -> {
                    val at = askedAt ?: now.also { askedAt = it }
                    state.secondsLeft = StillWatchingLive.secondsLeft(now, at)
                    delay(250)
                }
                // The prompt answers on the release (and takes Back's); it closes itself then.
                StillWatchingLive.Step.WAIT -> delay(100)
                StillWatchingLive.Step.STOP -> {
                    state.secondsLeft = null
                    player.stopForIdle()
                    return@LaunchedEffect
                }
            }
        }
    }
    return state
}

/**
 * Whether the idle time counts now (see [StillWatchingLive.counts]). Called only with the setting on: off, nothing is
 * collected, so a channel change or the app pausing redraws nothing more than before.
 */
@Composable
internal fun stillWatchingLiveCounts(player: PlayerController, multiView: Boolean, otherDialog: Boolean): Boolean {
    // A boolean, so a channel change doesn't redraw everything around it.
    val liveChannel by remember { player.current.map { it != null }.distinctUntilChanged() }.collectAsState(false)
    val inPip by player.inPip.collectAsState()
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    return StillWatchingLive.counts(
        channelOn = liveChannel, multiView = multiView, inPip = inPip,
        onScreen = lifecycleState.isAtLeast(Lifecycle.State.STARTED), otherDialog = otherDialog,
    )
}

/** The question with its countdown, or the note after it stopped the channel; any key, touch or Back answers. */
@Composable
internal fun StillWatchingLivePrompt(state: StillWatchingLiveState, stopped: Boolean, onResume: () -> Unit) {
    val left = state.secondsLeft
    val answer: () -> Unit = if (stopped) onResume else ({ StillWatchingLive.noteInput(); state.secondsLeft = null })
    if (!stopped && left == null) return
    BackHandler(onBack = answer)
    Box(Modifier.onPreviewKeyEvent { state.onKey(it.nativeKeyEvent, answer) }) {
        if (stopped) {
            ChoiceDialog(
                t("Playback stopped"), listOf(Choice(t("Keep watching"), false, answer)),
                message = t("Nobody pressed a key for a while. Press any key to watch again."),
                tag = "live_idle_stopped", onDismiss = answer,
            )
        } else {
            ChoiceDialog(
                t("Still watching?"), listOf(Choice(t("Keep watching"), false, answer)),
                message = tf("The channel stops in %d s", left ?: 0),
                tag = "live_still_watching", onDismiss = answer,
            )
        }
    }
}
