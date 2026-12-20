package app.tiviate.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.account.ServerAddress
import app.tiviate.data.account.SignOutResult
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Settings → Account (Sedate TV): who this TV is signed in as, Sync now, Sign out, or Sign in. */
@Composable
internal fun AccountSection() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val info by graph.account.info.collectAsStateWithLifecycle()
    var confirmOut by remember { mutableStateOf(false) }
    var syncing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    SectionColumn {
        Part("acct_h") { Heading(t("Account")) }
        val i = info
        if (i == null) {
            Caption(t("Sign in to keep your playlists, favourites and settings the same on every TV you use."))
            NavRow(t("Sign in"), { SettingsMemory.openedFrom = "account_sign_in"; nav.push(Screen.SignIn) }, tag = "setting_account_sign_in", modifier = pageRow("account_sign_in")) // Sedate TV (round 6): Back returns to this row
        } else {
            InfoRow(tf("Signed in as %s", i.email))
            InfoRow(tf("Server %s", ServerAddress.display(i.serverUrl)))
            Caption(t("This TV's own settings are kept on your account, so they can be changed for you from the account's manager."))
            // One line when the last sync could not finish (the server refused a mass delete, or it is unreachable).
            graph.accountSync?.status?.collectAsStateWithLifecycle()?.value?.problem?.let { InfoRow(it) }
            val syncNow = graph.accountSyncNow
            if (syncNow != null) {
                NavRow(if (syncing) t("Syncing…") else t("Sync now"), {
                    if (!syncing) graph.appScope.launch {
                        syncing = true
                        message = null
                        message = try { syncNow(); t("Synced.") } catch (e: CancellationException) { throw e } catch (e: Exception) { t("Sync failed. Check this TV's internet connection.") }
                        syncing = false
                    }
                }, tag = "setting_account_sync")
            }
            if (!confirmOut) {
                NavRow(t("Sign out"), { confirmOut = true; message = null }, tag = "setting_account_sign_out", destructive = true)
            } else {
                // Sedate TV (round 6): Cancel first, with the focus on it; Back is Cancel too.
                val cancel = remember { androidx.compose.ui.focus.FocusRequester() }
                androidx.compose.runtime.LaunchedEffect(Unit) { app.tiviate.ui.player.focusSoon(cancel) }
                androidx.activity.compose.BackHandler { confirmOut = false }
                Caption(t("Sign out of this TV? Keep its playlists and settings, or remove them from this TV."))
                NavRow(t("Cancel"), { confirmOut = false }, tag = "setting_account_cancel", modifier = Modifier.focusRequester(cancel))
                NavRow(t("Sign out and keep playlists and settings"), { signOut(graph, nav, i.serverUrl, wipe = false) { message = it; confirmOut = false } }, tag = "setting_account_keep", destructive = true)
                NavRow(t("Sign out and remove playlists and settings"), { signOut(graph, nav, i.serverUrl, wipe = true) { message = it; confirmOut = false } }, danger = true, tag = "setting_account_remove")
            }
        }
        message?.let { Text(it, Modifier.testTag("setting_account_status"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
    }
}

/** Tells the server this TV signs out (when it can), then forgets the account here; [wipe] also removes the account's data. */
private fun signOut(graph: app.tiviate.AppGraph, nav: app.tiviate.ui.Navigator, server: String, wipe: Boolean, done: (String?) -> Unit) {
    graph.appScope.launch {
        val token = graph.account.token()
        val result = if (token != null) graph.accountClient.signOut(server, token) else SignOutResult.Done
        if (wipe) runCatching { graph.player.stop() }
        graph.account.forget(wipe)
        if (wipe && graph.db.playlists().all().isEmpty()) nav.replaceAll(Screen.Welcome)
        done(
            if (result == SignOutResult.Failed) t("Signed out on this TV. The server couldn't be reached, so also remove this TV on your account page.")
            else null,
        )
    }
}
