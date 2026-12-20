package app.tiviate.ui.account

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.BuildConfig
import app.tiviate.data.PhoneLink
import app.tiviate.data.account.AccountInfo
import app.tiviate.data.account.ConnectResult
import app.tiviate.data.account.DeviceSignIn
import app.tiviate.data.account.DeviceStart
import app.tiviate.data.account.ServerAddress
import app.tiviate.data.account.connectToServer
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.PhonePanel
import app.tiviate.ui.components.QrImage
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private sealed interface Phase {
    data object Connecting : Phase
    data object NeedServer : Phase
    data class Code(val start: DeviceStart) : Phase
    data object Denied : Phase
    data object Unreachable : Phase
    data class Setup(val info: AccountInfo) : Phase
    data class Done(val setupFailed: Boolean) : Phase
}

/** The words for an address that was refused. Generic on purpose: they never repeat what was typed. */
internal fun connectError(r: ConnectResult): String? = when (r) {
    is ConnectResult.Ok -> null
    is ConnectResult.BadAddress -> when (r.problem) {
        ServerAddress.Problem.EMPTY -> t("Type the address of your Sedate TV server.")
        ServerAddress.Problem.INVALID -> t("That address doesn't look right.")
        ServerAddress.Problem.INSECURE -> t("Use an address that starts with https://. Plain http only works on your home network.")
    }
    ConnectResult.NoServer -> t("Can't reach a Sedate TV server at that address.")
}

/**
 * Sedate TV's sign-in: the code and QR code to approve on a phone, then the first setup and "You're all set".
 * With no server known yet (the public build, the first time) the phone types the server's address first.
 */
@Composable
fun SignInScreen() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val saved by graph.account.savedServer.collectAsStateWithLifecycle()
    var server by remember { mutableStateOf(BuildConfig.ACCOUNT_SERVER.ifEmpty { null } ?: saved) }
    var phase by remember { mutableStateOf<Phase>(Phase.Connecting) }
    var attempt by remember { mutableIntStateOf(0) }
    // A sign-in the phone's page already started on a freshly typed server: the TV polls that same code.
    var preStart by remember { mutableStateOf<DeviceStart?>(null) }
    var typed by remember { mutableStateOf("") }
    var typedError by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val back = remember { FocusRequester() }
    val action = remember { FocusRequester() }

    // Opened while already signed in (a TV whose first setup did not bring a playlist): run the setup again.
    val already = remember { graph.account.info.value }

    // The device sign-in itself: starts again on "Try again", on a new server and when the code expired.
    LaunchedEffect(server, attempt) {
        if (already != null) { phase = Phase.Setup(already); return@LaunchedEffect }
        val s = server
        if (s == null) { phase = Phase.NeedServer; return@LaunchedEffect }
        phase = Phase.Connecting
        val first = preStart
        preStart = null
        val flow = DeviceSignIn(graph.accountClient, android.os.Build.MODEL.orEmpty().ifBlank { "Android TV" }, BuildConfig.VERSION_NAME)
        when (val o = flow.run(s, first) { phase = Phase.Code(it) }) {
            is DeviceSignIn.Outcome.Approved -> {
                val a = o.approved
                val info = AccountInfo(s, a.accountId, a.email, a.name, a.deviceId)
                graph.account.signedIn(info, a.token)
                phase = Phase.Setup(info)
            }
            DeviceSignIn.Outcome.Denied -> phase = Phase.Denied
            DeviceSignIn.Outcome.Unreachable -> phase = Phase.Unreachable
        }
    }

    // The first setup: the account sync's, when it is plugged in; otherwise the steps just complete.
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(phase is Phase.Setup) {
        if (phase !is Phase.Setup) return@LaunchedEffect
        step = 0
        val sync = graph.accountFirstSync
        var failed = false
        if (sync != null) {
            try { sync.run { step = it.coerceIn(0, 2) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failed = true; android.util.Log.w("Sedate", "First sync failed", e) }
        } else {
            for (i in 0..2) { step = i; delay(600) }
        }
        step = 3
        delay(400)
        phase = Phase.Done(failed)
    }

    fun startWatching() {
        scope.launch {
            val playlists = graph.db.playlists().all()
            if (playlists.isEmpty()) { nav.replaceAll(Screen.Welcome); return@launch }
            val settings = graph.settings.settings.first()
            val active = playlists.firstOrNull { it.id == settings.activePlaylistId } ?: playlists.first()
            if (settings.activePlaylistId != active.id) graph.settings.update { it.copy(activePlaylistId = active.id) }
            nav.replaceAll(Screen.Player)
        }
    }

    /** An address from the phone's page or this TV's own field: checked, saved, and the sign-in started on it. */
    suspend fun connect(address: String): ConnectResult {
        val r = connectToServer(graph.accountClient, address, android.os.Build.MODEL.orEmpty().ifBlank { "Android TV" }, BuildConfig.VERSION_NAME) { graph.account.saveServer(it) }
        if (r is ConnectResult.Ok) withContext(Dispatchers.Main) { preStart = r.start; server = r.url; attempt++ }
        return r
    }

    val p = phase
    BackHandler(enabled = p is Phase.Setup) { /* leaving now would stop the setup half way */ }
    BackHandler(enabled = p is Phase.Done) { startWatching() }

    // Code, setting up and done fade into one another; each keeps the phase it was showing while it fades out.
    val group = when (p) { is Phase.Setup -> 1; is Phase.Done -> 2; else -> 0 }
    val shown = remember { mutableMapOf<Int, Phase>() }
    shown[group] = p
    LaunchedEffect(p is Phase.Done) { if (p is Phase.Done) focusSoon(action) }
    LaunchedEffect(group == 0) { if (group == 0) focusSoon(back) }
    LaunchedEffect(p is Phase.Denied || p is Phase.Unreachable) { if (p is Phase.Denied || p is Phase.Unreachable) focusSoon(action) }
    Crossfade(group, animationSpec = if (ThemeState.animations) tween(240) else snap(), label = "signin-phase") { g ->
        val ph = shown[g] ?: p
        if (g != 0) SetupView(ph, step, ::startWatching, action)
        else SignInBody(ph, server, typed, checking, typedError, back, action,
            onBack = { nav.back() }, onRetry = { attempt++ },
            onOtherServer = {
                scope.launch { graph.account.saveServer(null) }
                preStart = null; typed = ""; typedError = null; server = null; attempt++
            },
            onTyped = { typed = it.trim(); typedError = null },
            onContinue = {
                if (!checking) scope.launch {
                    checking = true
                    typedError = connectError(connect(typed))
                    checking = false
                }
            },
            connect = { connect(it) })
    }
}

/** The sign-in screen itself (before the first setup): the heading and Back on the left, the phase's panel on the right. */
@Composable
private fun SignInBody(
    p: Phase, server: String?, typed: String, checking: Boolean, typedError: String?,
    back: FocusRequester, action: FocusRequester,
    onBack: () -> Unit, onRetry: () -> Unit, onOtherServer: () -> Unit, onTyped: (String) -> Unit, onContinue: () -> Unit,
    connect: suspend (String) -> ConnectResult,
) {
    Row(
        Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 32.dp).testTag("signin_screen"),
        horizontalArrangement = Arrangement.spacedBy(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(t("Sign in"), style = TextStyle(color = Tokens.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold))
            Text(t("Point your phone camera at the code. No typing on the remote."), Modifier.widthIn(max = 340.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, lineHeight = 22.sp))
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(t("Back"), onBack, Modifier.focusRequester(back), tag = "signin_back")
            }
            if (BuildConfig.ACCOUNT_SERVER.isEmpty() && server != null) {
                SmallLink(t("Use a different server"), "signin_other_server", onOtherServer)
            }
        }
        Column(
            Modifier.weight(1.2f).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Crossfade(p, animationSpec = if (ThemeState.animations) tween(200) else snap(), label = "signin-panel") { ph -> when (ph) {
                Phase.Connecting -> Panel { Waiting(t("Contacting the server…")) }
                is Phase.Code -> CodePanel(ph.start)
                Phase.Denied -> Panel {
                    Text(t("That sign-in was cancelled on the phone."), Modifier.testTag("signin_denied"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                    ActionButton(t("Try again"), onRetry, Modifier.focusRequester(action), primary = true, tag = "signin_retry")
                }
                Phase.Unreachable -> Panel {
                    Text(t("Can't reach the server. Check this TV's internet connection."), Modifier.testTag("signin_unreachable"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
                    ActionButton(t("Try again"), onRetry, Modifier.focusRequester(action), primary = true, tag = "signin_retry")
                }
                Phase.NeedServer -> Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    PhonePanel(
                        PhoneLink.Form.SERVER, onReceive = {},
                        onAsk = { fields ->
                            val r = connect(fields["address"].orEmpty())
                            val answer = JSONObject()
                            if (r is ConnectResult.Ok) answer.put("ok", true).put("url", r.start.verificationUriComplete)
                            else answer.put("ok", false).put("error", connectError(r).orEmpty())
                            answer.toString()
                        },
                    )
                    Column(
                        Modifier.fillMaxWidth().background(Tokens.Surface, Tokens.Shape).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(t("Or type it here with the remote."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                        TvTextField(t("Server address"), typed, onTyped, tag = "signin_server_field", hint = "tv.example.com")
                        typedError?.let { Text(it, Modifier.testTag("signin_server_error"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize)) }
                        ActionButton(if (checking) t("Checking…") else t("Continue"), onContinue, primary = true, tag = "signin_server_go")
                    }
                }
                else -> {}
            } }
        }
    }
}

/** The right-hand panel of design 2: the QR code, the code to type, and what the TV is waiting for. */
@Composable
private fun CodePanel(start: DeviceStart) {
    Panel {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            QrImage(start.verificationUriComplete, 180.dp, Modifier.testTag("signin_qr"))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tf("Or enter this code at %s", ServerAddress.display(start.verificationUri)), Modifier.widthIn(max = 260.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, lineHeight = 21.sp))
                Text(start.displayCode, Modifier.testTag("signin_code"), maxLines = 1, softWrap = false, style = TextStyle(color = Tokens.Cyan, fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp))
                Waiting(t("Waiting for your phone…"))
            }
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(
        Modifier.background(Tokens.Surface, Tokens.Shape).padding(20.dp).testTag("signin_panel"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) { content() }
}

/** A plain status line with a pulsing dot. */
@Composable
private fun Waiting(text: String) {
    Row(Modifier.testTag("signin_status"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Dot(pulse = true, filled = true)
        Text(text, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
    }
}

@Composable
private fun Dot(pulse: Boolean, filled: Boolean) {
    val alpha = if (pulse && ThemeState.animations) {
        rememberInfiniteTransition(label = "dot").animateFloat(0.3f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha").value
    } else 1f
    Box(
        Modifier.size(10.dp).alpha(alpha).let {
            if (filled) it.background(Tokens.Cyan, CircleShape) else it.border(1.5.dp, Tokens.TextSecondary, CircleShape)
        },
    )
}

/** A small text link: a focusable line, no button. */
@Composable
private fun SmallLink(text: String, tag: String, onClick: () -> Unit) {
    FocusSurface(onClick, Modifier.testTag(tag), shape = Tokens.SmallShape, container = androidx.compose.ui.graphics.Color.Transparent) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
    }
}

/** Designs 3 and 4: "Setting up <name>'s TV" with its checklist, then "You're all set". */
@Composable
private fun SetupView(p: Phase, step: Int, onStart: () -> Unit, focus: FocusRequester) {
    val info = (p as? Phase.Setup)?.info ?: LocalGraph.current.account.info.value
    val done = p is Phase.Done
    Column(
        Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 32.dp).testTag("signin_setup"),
        verticalArrangement = Arrangement.Center,
    ) {
        if (done) {
            Text(t("You're all set"), Modifier.testTag("signin_done"), style = TextStyle(color = Tokens.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold))
            Text(
                if ((p as Phase.Done).setupFailed) t("Signed in, but setting up didn't finish. You can start watching and use Sync now in Settings.")
                else t("This TV is signed in and ready."),
                Modifier.padding(top = 10.dp).widthIn(max = 460.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, lineHeight = 22.sp),
            )
            Box(Modifier.padding(top = 22.dp)) { ActionButton(t("Start watching"), onStart, Modifier.focusRequester(focus), primary = true, tag = "signin_start") }
        } else {
            val name = info?.name.orEmpty().trim()
            Text(if (name.isEmpty()) t("Setting up this TV") else tf("Setting up %s's TV", name), style = TextStyle(color = Tokens.Text, fontSize = 32.sp, fontWeight = FontWeight.Bold))
            Text(tf("Signed in as %s. Nothing more to do on the remote.", info?.email.orEmpty()), Modifier.padding(top = 10.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize))
            Column(Modifier.padding(top = 22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(t("Getting playlist"), t("Loading the guide"), t("Applying settings and favourites")).forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("signin_step_$i")) {
                        // Finished: a check. Current: the pulsing amber dot. Still to come: an empty ring.
                        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                            if (i < step) Icon(Icons.Rounded.Check, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(18.dp).testTag("signin_step_${i}_done"))
                            else Dot(pulse = i == step, filled = i == step)
                        }
                        Text(label, style = TextStyle(color = if (i <= step) Tokens.Text else Tokens.TextSecondary, fontSize = (Tokens.BodySize.value + 1).sp))
                    }
                }
            }
        }
    }
}
