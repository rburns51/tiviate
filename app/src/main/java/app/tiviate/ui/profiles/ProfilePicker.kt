package app.tiviate.ui.profiles

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.tiviate.AppGraph
import app.tiviate.data.AppSettings
import app.tiviate.data.Category
import app.tiviate.data.ChannelQuery
import app.tiviate.data.Parental
import app.tiviate.data.db.ProfileEntity
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.PinDialog
import app.tiviate.ui.player.Choice
import app.tiviate.ui.player.ChoiceDialog
import app.tiviate.ui.t
import app.tiviate.ui.tf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** "Who's watching?" (Settings → Profiles): picks a profile; leaving a kids profile needs the PIN. */
@Composable
fun ProfilePicker(onDone: () -> Unit) {
    val graph = LocalGraph.current
    val profiles by graph.profiles.observe().collectAsState(initial = emptyList())
    val settings by graph.settings.settings.collectAsState(initial = AppSettings())
    var leaving by remember { mutableStateOf<ProfileEntity?>(null) }
    val active = profiles.firstOrNull { it.id == settings.activeProfileId }
    // On TV the choice dialog leaves Back to its owner: without this, Back went to the guide behind and the picker stayed
    // (the owner, 15 Dec 2026). Back keeps the profile in use; the PIN dialog has its own Back.
    androidx.activity.compose.BackHandler(enabled = leaving == null) { onDone() }
    fun go(p: ProfileEntity) {
        onDone()
        graph.appScope.launch { switchProfile(graph, p) }
    }
    leaving?.let { p ->
        PinDialog(
            if (active?.kids == true) t("Enter the PIN to leave the kids profile") else tf("Enter the PIN for %s", p.name),
            onPin = { pin -> Parental.matches(settings, pin).also { ok -> if (ok) go(p) } }, onCancel = { leaving = null },
        )
        return
    }
    ChoiceDialog(
        t("Who's watching?"),
        profiles.map { p ->
            val locked = settings.pinHash != null && p.id.toString() in settings.lockedProfiles
            Choice(if (p.kids) p.name + " · " + t("Kids") else if (locked) p.name + " · " + t("PIN") else p.name, p.id == active?.id) {
                when {
                    p.id == active?.id -> onDone()
                    app.tiviate.data.Profiles.needsPin(settings, active, p) -> leaving = p
                    else -> go(p)
                }
            }
        },
        tag = "profile_picker", onDismiss = onDone,
    )
}

/** Switches to [p]; a kids profile starts on its first channel (the one playing may be outside its groups). */
suspend fun switchProfile(graph: AppGraph, p: ProfileEntity) {
    graph.profiles.switchTo(p.id)
    if (!p.kids) return
    val s = graph.settings.settings.first()
    val pid = s.activePlaylistId ?: return
    val group = graph.db.channels().categories(pid).first().firstOrNull()?.name
    val first = group?.let { graph.db.channels().listRaw(ChannelQuery.select(pid, Category.Group(it), s.channelSort)).firstOrNull() }
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        if (first == null) graph.player.stop() else graph.player.tune(first, graph.playlists.get(pid)?.userAgent, app.tiviate.player.TuneOrigin.START)
    }
}
