package app.tiviate.ui.settings

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.tiviate.data.update.AutoUpdatePolicy
import app.tiviate.data.update.AutoUpdater
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.t
import kotlinx.coroutines.launch

/**
 * Settings → About → Updates: "Install updates automatically" (Sedate, data/update/AutoUpdater). The caption says what
 * this TV can do: Android 12+ installs out of sight; older Android asks once at start; without "Install unknown apps"
 * nothing can be installed, and turning the switch on opens that setting.
 */
@Composable
internal fun AutoUpdateRow(on: Boolean) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember { mutableStateOf(AutoUpdater.mayInstallApps(context)) }
    // Back from the system's "Install unknown apps" page: read it again.
    LifecycleResumeEffect(Unit) {
        allowed = AutoUpdater.mayInstallApps(context)
        onPauseOrDispose {}
    }
    val caption = when {
        !allowed -> t("Allow Tiviate to install apps first. Turning this on opens that setting.")
        Build.VERSION.SDK_INT >= AutoUpdatePolicy.QUIET_MIN_SDK ->
            t("New versions download over Wi-Fi or Ethernet and install while Tiviate is not on screen, never during playback or a recording.")
        else -> t("New versions download over Wi-Fi or Ethernet. When Tiviate starts, Android asks once before installing each one.")
    }
    ToggleRow(t("Install updates automatically"), on, {
        if (!on && !allowed) AutoUpdater.askInstallPermission(context)
        scope.launch { graph.settings.update { it.copy(autoInstallUpdates = !it.autoInstallUpdates) } }
    }, tag = "setting_auto_install_updates", caption = caption)
}
