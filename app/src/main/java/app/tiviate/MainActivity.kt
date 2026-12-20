package app.tiviate

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.tiviate.data.sync.SyncScheduler
import app.tiviate.ui.AppRoot
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.theme.TiviateTheme

/** Older code and the tests know the activity by this name (it is also the default launcher entry, an alias). */
typealias MainActivity = TiviateActivity

class TiviateActivity : ComponentActivity() {

    private val graph get() = (application as TiviateApp).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // GitHub #115 (Huawei): Back at the first screen closed Tiviate while "Keep playing in the background" went on, and
        // coming back built every screen again, which stopped and reloaded the stream. With the sound going on, Back now
        // leaves Tiviate as Home does (Android 12 and later already do so). Added first, so every screen's own Back wins.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val player = graph.player
                if (app.tiviate.player.BackgroundPlayback.wanted(onTv, player.backgroundPlayback, player.engine.state.value.isPlaying, isInPictureInPictureMode)) {
                    moveTaskToBack(true)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        // TVs stay landscape; phones and tablets turn freely (upright = video and list, sideways = fullscreen).
        if (app.tiviate.ui.forcedFormFactor == app.tiviate.ui.FormFactor.TV || app.tiviate.ui.isTvDevice(this)) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            app.tiviate.ui.phone.Rotation.free(this)
            // "Turn with the device, even with auto-rotate off" (discussion #69), applied as soon as it changes.
            lifecycleScope.launch {
                graph.settings.settings.map { it.followTilt }.distinctUntilChanged().collect { app.tiviate.ui.phone.Rotation.setFollowTilt(this@TiviateActivity, it) }
            }
            // The theme's fullscreen flag (for TVs) hid the status bar on phones too (GitHub #73): with "Show the status bar"
            // on, only fullscreen video hides it (AppRoot's immersive mode); off, it stays hidden as before.
            lifecycleScope.launch {
                graph.settings.settings.map { it.statusBarUpright }.distinctUntilChanged().collect { keep ->
                    if (keep) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    else window.addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
                }
            }
            // Draw under see-through system bars (the screens keep clear of them); light icons on the dark app.
            enableEdgeToEdge(
                statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            )
            // The screens shrink above the on-screen keyboard instead of being covered by it.
            @Suppress("DEPRECATION")
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        setContent {
            val settings by graph.settings.screenSettings.collectAsState(initial = app.tiviate.data.AppSettings())
            TiviateTheme(settings) {
                CompositionLocalProvider(LocalGraph provides graph) { AppRoot() }
            }
        }
        HomeChannels.parse(intent?.dataString)?.let { graph.openChannel.value = it }
        HomeChannels.parseTitle(intent?.dataString)?.let { graph.openTitle.value = it }
        // Not again after a restore restarts the screen, nor when Tiviate is reopened from Recents (Android replays the
        // intent that opened the file there; GitHub #45).
        if (savedInstanceState == null && intent.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            backupFileIn(intent)?.let { graph.restoreRequest.value = it }
        }
        HomeChannels.start(this, graph)
        if (Build.VERSION.SDK_INT >= 33) {
            lifecycleScope.launch {
                graph.settings.settings.first { it.reminders.isNotEmpty() }
                if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
                }
            }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            SyncScheduler.schedulePeriodic(this@TiviateActivity, graph.settings.settings.first().updateIntervalHours)
        }
        // Sleep timer fired: playback has stopped; leave the app so the TV can go to sleep.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.player.sleepDue.collect { due -> if (due) { graph.player.consumeSleepDue(); finish() } }
            }
        }
    }

    /**
     * The remote's Back always goes to the app's back handling. Without this, Compose may spend Back
     * on moving focus out of a list (focus "exit"), so Back would not close an open channel list.
     */
    private var longBackFired = false
    private var failsafeFired = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // "Still watching?" on live TV: every key the viewer presses (Back included) is a sign of life. Just a clock read.
        app.tiviate.player.StillWatchingLive.noteInput()
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) { longBackFired = false; failsafeFired = false }
                    // Held Back (about half a second): straight back to the player.
                    if (!longBackFired && event.eventTime - event.downTime >= LONG_BACK_MS) {
                        longBackFired = true
                        graph.longBack.tryEmit(Unit)
                    }
                    // Held on (5 s): the failsafe of Settings → Remote buttons, the normal keys come back.
                    if (!failsafeFired && event.eventTime - event.downTime >= app.tiviate.ui.player.RemoteButtons.FAILSAFE_MS) {
                        failsafeFired = true
                        restoreNormalKeys()
                    }
                }
                KeyEvent.ACTION_UP -> if (!event.isCanceled && !longBackFired) onBackPressedDispatcher.onBackPressed()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** A finger (or a mouse button) on the screen counts as watching too; a hovering mouse does not come here. */
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) app.tiviate.player.StillWatchingLive.noteInput()
        return super.dispatchTouchEvent(event)
    }

    private fun restoreNormalKeys() = lifecycleScope.launch {
        var changed = false
        graph.settings.update { s -> app.tiviate.ui.player.RemoteButtons.restoreNormalKeys(s).also { changed = it != s } }
        if (changed) android.widget.Toast.makeText(this@TiviateActivity, app.tiviate.ui.t("The remote's normal keys are back"), android.widget.Toast.LENGTH_LONG).show()
    }

    /** Picture-in-picture (16:9); Android 8+. */
    fun enterPip(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }.getOrDefault(false)
    }

    /** "Switch to picture-in-picture on Home": only where the video is in view (fullscreen, the phone's Live screen), only while something plays. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val player = graph.player
        if (player.pipOnHome && player.fullscreenVisible && player.engine.state.value.isPlaying) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        graph.player.inPip.value = isInPictureInPictureMode
    }

    private companion object {
        const val LONG_BACK_MS = 600L
    }

    override fun onDestroy() {
        app.tiviate.ui.phone.Rotation.release()
        super.onDestroy()
    }

    /** A file opened with Tiviate (a backup from a file manager), not a tiviate:// channel link. */
    private fun backupFileIn(intent: android.content.Intent?): android.net.Uri? =
        intent?.takeIf { it.action == android.content.Intent.ACTION_VIEW }?.data?.takeIf { it.scheme == "content" || it.scheme == "file" }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        HomeChannels.parse(intent.dataString)?.let { graph.openChannel.value = it }
        HomeChannels.parseTitle(intent.dataString)?.let { graph.openTitle.value = it }
        backupFileIn(intent)?.let { graph.restoreRequest.value = it }
    }

    /** "Keep playing in the background" took over when Tiviate left the screen (see [onPause]). */
    private var playingInBackground = false

    private val onTv get() = app.tiviate.ui.forcedFormFactor == app.tiviate.ui.FormFactor.TV || app.tiviate.ui.isTvDevice(this)

    // Started here, while still on screen: Android doesn't let a hidden app start a foreground service.
    override fun onPause() {
        super.onPause()
        val player = graph.player
        if (!isChangingConfigurations && !app.tiviate.player.ExternalPlayer.handedOff &&
            app.tiviate.player.BackgroundPlayback.wanted(onTv, player.backgroundPlayback, player.engine.state.value.isPlaying, isInPictureInPictureMode)
        ) {
            playingInBackground = runCatching { app.tiviate.player.BackgroundPlayback.start(this) }.isSuccess
        }
    }

    override fun onResume() {
        super.onResume()
        app.tiviate.player.ExternalPlayer.handedOff = false
        if (playingInBackground) {
            playingInBackground = false
            app.tiviate.player.BackgroundPlayback.stop(this)
        }
    }

    override fun onStart() {
        // A sleep timer that ended the sound in the background must not close Tiviate as it comes back.
        if (playingInBackground) graph.player.consumeSleepDue()
        // Before super.onStart(): the screens' start effects run in it and may tune the channel left playing (#86).
        graph.player.foreground = true
        super.onStart()
        // Settings → Sync: the other devices' changes come in when the app opens.
        graph.deviceSync.auto()
        graph.accountSync?.onForeground(graph.appScope)
        // Back from the TV's sleep or home screen: an old guide updates as it does when Tiviate starts (Reddit, n8th8n:
        // sync ran on wake, the guide check only at the first start). The first start is AppRoot's.
        if (wasHidden) lifecycleScope.launch {
            val s = graph.settings.settings.first()
            if (graph.playlists.needsStartSync(s.playlistUpdate, s.updateOnStart)) SyncScheduler.syncNow(this@TiviateActivity, atStart = true, delaySec = 45)
        }
    }

    /** Tiviate left the screen at least once since it started (see [onStart]). */
    private var wasHidden = false

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) wasHidden = true
        app.tiviate.ui.phone.Rotation.release()
        // Free the provider connection (many accounts allow only one) whenever the app leaves the screen,
        // unless "Keep playing in the background" goes on with it.
        if (!isChangingConfigurations && !playingInBackground) graph.player.onAppHidden()
        if (!isChangingConfigurations) graph.deviceSync.auto()
        // A new app icon picked in Settings: switched once Tiviate itself leaves the screen (see AppIcons). Not while a
        // file picker, an external player or the installer runs in Tiviate's task: switching closes the task with them.
        // The pending check first: it is a local read, while asking the system about the task can wait on it.
        if (!isChangingConfigurations && AppIcons.pending(this) != null && tiviateOnTop()) AppIcons.applyPending(this)
    }

    private fun tiviateOnTop(): Boolean = runCatching {
        getSystemService(android.app.ActivityManager::class.java).appTasks.firstOrNull()?.taskInfo?.topActivity?.packageName == packageName
    }.getOrDefault(false)
}
