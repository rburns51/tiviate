package app.tiviate.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.core.qr.QrCode
import app.tiviate.data.PhoneAddress
import app.tiviate.data.PhoneLink
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Easier with your phone": the address, a QR code that opens it with the code filled in, and the code. What the
 * phone sends goes to [onReceive] (on the main thread); the page is served only while this panel is shown.
 */
@Composable
fun PhonePanel(
    form: PhoneLink.Form, onReceive: suspend (Map<String, String>) -> Unit, modifier: Modifier = Modifier,
    /** Organise from your phone: the page's questions, answered as JSON (on the page's own thread). */
    onAsk: (suspend (Map<String, String>) -> String)? = null,
    /** PLAYLIST: the kind of playlist this screen shows, and what to do when the phone picks another ([PhoneLink.TYPES]). */
    startType: String? = null,
    onType: ((String) -> Unit)? = null,
    /**
     * Sedate TV (round 6): this panel's own purpose line and last step, where the same phone page serves another task
     * (restoring a backup showed the edit channels text).
     */
    purpose: String? = null,
    lastStep: String? = null,
) {
    val scope = rememberCoroutineScope()
    val receive by rememberUpdatedState(onReceive)
    val ask by rememberUpdatedState(onAsk)
    val typed by rememberUpdatedState(onType)
    var status by remember { mutableStateOf<String?>(null) }
    val link = remember(form) {
        PhoneLink(
            form,
            onAsk = if (onAsk == null) null else { fields -> kotlinx.coroutines.runBlocking { ask?.invoke(fields) ?: "{}" } },
            onType = if (onType == null) null else { type -> scope.launch(Dispatchers.Main) { typed?.invoke(type) } },
        ) { fields ->
            scope.launch(Dispatchers.Main) {
                status = t("Received from your phone.")
                receive(fields)
            }
        }
    }
    if (startType != null) link.startType = startType
    var running by remember { mutableStateOf(false) }
    // The port is state: a restart may land on another one, and the address and QR code must follow it.
    var port by remember { mutableIntStateOf(0) }
    DisposableEffect(link) {
        running = link.start()
        port = link.port
        onDispose { link.stop() }
    }
    // While the panel shows, the page must stay up: every few seconds it is asked whether it still answers, and
    // started again when it doesn't, off the main thread (the check waits).
    LaunchedEffect(link) {
        while (true) {
            delay(ALIVE_CHECK_MS)
            try {
                // Asked twice, so one slow moment on a busy box doesn't restart a page that is fine.
                running = withContext(Dispatchers.IO) { link.answers() || link.answers() || run { link.stop(); link.start() } }
                port = link.port
            } catch (e: kotlinx.coroutines.CancellationException) {
                // The panel left while a restart was under way: whatever it started is stopped again.
                link.stop()
                throw e
            }
        }
    }
    val code by link.code.collectAsState()
    // Looked up again every few seconds while the panel shows: the TV may join the Wi-Fi, or change network, after
    // it opened. The first address goes into the QR code; any others (Wi-Fi and Ethernet together) are listed.
    // The port is the state above, so the address and QR code also follow a restart on another port.
    val context = LocalContext.current.applicationContext
    // Only a changed answer reaches the panel, and the waiting happens off Compose's clock (see PhoneAddress.updates).
    val first = remember { PhoneAddress.find(context) }
    val reach by remember { PhoneAddress.updates(ADDRESS_CHECK_MS) { PhoneAddress.find(context) } }.collectAsState(first)
    val addresses = if (running) reach.hosts.map { "http://$it:$port" } else emptyList()
    val address = addresses.firstOrNull()
    // A rounded panel as in Settings: a phone badge and title, the steps, the code beside the QR in a pill.
    // Minimalist: a square-ish panel, no badge, the code as plain accent text.
    val minimal = Tokens.minimal
    Column(
        modifier.background(Tokens.Surface, if (minimal) Tokens.Shape else androidx.compose.foundation.shape.RoundedCornerShape(24.dp)).padding(if (minimal) 14.dp else 18.dp).testTag("phone_panel"),
        verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (Tokens.RowIcons) RowIcon(androidx.compose.material.icons.Icons.Rounded.Smartphone)
            Text(t("Easier with your phone"), style = TextStyle(color = Tokens.Text, fontSize = if (minimal) Tokens.BodySize else 17.sp, fontWeight = if (minimal) FontWeight.SemiBold else FontWeight.Bold))
        }
        // Sedate TV: what this panel is for, under its name.
        if (app.tiviate.BuildConfig.SEDATE) (purpose ?: app.tiviate.ui.settings.SedateCopy.phoneHelp(form))?.let {
            Text(t(it), modifier = Modifier.testTag("phone_purpose"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        }
        if (!running) {
            Text(
                t("The page for the phone couldn't start on this device. Close this and open it again. If it stays like this, restart the app."),
                modifier = Modifier.testTag("phone_not_started"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
            )
            return@Column
        }
        if (address == null) {
            Text(t("Connect this TV to your Wi-Fi or network to send the details from a phone."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
            return@Column
        }
        Step(1, t("Connect your phone to the same Wi-Fi as this TV."))
        Step(2, t("Scan the code with the phone's camera, or open this address in its browser:"))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            QrImage("$address/?code=$code", 108.dp, Modifier.clip(if (minimal) Tokens.SmallShape else androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).testTag("phone_qr"))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(address, modifier = Modifier.testTag("phone_address"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                if (addresses.size > 1) Text(
                    tf("If that doesn't open, try: %s", addresses.drop(1).joinToString("  ")),
                    modifier = Modifier.testTag("phone_address_other"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
                Text(t("Code"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                Text(
                    code,
                    modifier = (if (minimal) Modifier else Modifier.background(Tokens.Selected, Tokens.PillShape).padding(horizontal = 14.dp, vertical = 2.dp)).testTag("phone_code"),
                    style = TextStyle(color = Tokens.Cyan, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp),
                )
            }
        }
        Step(3, t("Enter the code shown here (scanning fills it in)."))
        Step(4, lastStep ?: when (form) {
            PhoneLink.Form.PLAYLIST -> t("Send your login, a link or an M3U file. The playlist then loads here.")
            PhoneLink.Form.KEYS -> t("Paste your keys and send them. They're saved and checked here.")
            PhoneLink.Form.SERVER -> t("Type your server's address on the phone. The phone then goes on to sign in.")
            PhoneLink.Form.ORGANISE, PhoneLink.Form.SYNC -> t("Hide, rename and move groups and channels on the phone; changes show here at once.")
        })
        // The causes the app can't fix, said where the address is: a VPN on this device (Android knows), or the phone
        // not really on this network.
        Text(
            if (reach.vpn) t("A VPN is on. If the page doesn't open on the phone, turn the VPN off for a moment, or allow local network access in the VPN app.")
            else t("Page doesn't open? The phone must be on this same network, not on mobile data or a guest Wi-Fi, and with no VPN.") +
                // Sedate TV (ui-fix): the TV on the phone's own hotspot is the case people hit most, said on its own.
                " " + t("A phone that shares its hotspot with this TV usually can't open the page, so use another phone or a computer on the same network."),
            modifier = Modifier.testTag("phone_help"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
        )
        status?.let { Text(it, modifier = Modifier.testTag("phone_status"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold)) }
    }
}

/** How often the panel checks that its page still answers. */
private const val ALIVE_CHECK_MS = 5_000L
/** How often the panel looks up the device's addresses again while it shows. */
private const val ADDRESS_CHECK_MS = 3_000L

@Composable
private fun Step(n: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        // Minimalist: the step's number as plain accent text, no round badge.
        Box(Modifier.size(22.dp).then(if (Tokens.minimal) Modifier else Modifier.background(Tokens.Selected, CircleShape)), contentAlignment = Alignment.Center) {
            Text("$n", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold))
        }
        Text(text, modifier = Modifier.fillMaxWidth(), style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize))
    }
}

/** [text] as a QR code: dark modules on white, with the quiet zone phones need around it. */
@Composable
fun QrImage(text: String, size: Dp, modifier: Modifier = Modifier) {
    val grid = remember(text) { QrCode.encode(text) } ?: return
    Canvas(modifier.size(size).semantics { contentDescription = text }) {
        val quiet = 4
        val n = grid.size + 2 * quiet
        val cell = this.size.width / n
        drawRect(Color.White)
        for (y in grid.indices) for (x in grid.indices) {
            if (grid[y][x]) drawRect(Color.Black, topLeft = Offset((x + quiet) * cell, (y + quiet) * cell), size = Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
