package app.tiviate.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.player.ExternalHandOff
import app.tiviate.player.Outside
import app.tiviate.player.PlayerController
import app.tiviate.player.TuneOrigin
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens

/**
 * Sedate TV (reddit-fixes, report B2): with "Always open channels in another player" on, nothing plays in Tiviate's own
 * player by itself. The player screen says so for the current channel, with "Open in <player>" and "Watch here".
 */
@Composable
internal fun OutsideCard(controller: PlayerController) {
    val outside by controller.outside.collectAsState()
    val o = outside ?: return
    val context = LocalContext.current
    val player = remember(o) { ExternalHandOff.playerName(context) }
    val first = remember { FocusRequester() }
    LaunchedEffect(o) { focusSoon(first) }
    val (title, body) = outsideText(o.why)
    Box(Modifier.fillMaxSize().background(Tokens.Scrim).testTag("outside_card"), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .focusProperties { onExit = { cancelFocusChange() } } // the options behind the card stay out of reach
                .focusGroup()
                .background(Tokens.Surface, Tokens.Shape)
                .border(1.dp, Tokens.Outline, Tokens.Shape)
                .then(if (Tokens.minimal) Modifier.padding(horizontal = 24.dp, vertical = 20.dp) else Modifier.padding(horizontal = 36.dp, vertical = 32.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp),
        ) {
            Text("${o.channel.number}  ·  ${o.channel.name}", maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
            Text(title, style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
            Text(body, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.BodySize, textAlign = TextAlign.Center))
            Spacer(Modifier.height(if (Tokens.minimal) 4.dp else 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
                ActionButton(
                    player?.let { tf("Open in %s", it) } ?: t("Open in another player"),
                    { controller.tune(o.channel, o.userAgent, TuneOrigin.VIEWER) },
                    Modifier.focusRequester(first), primary = true, tag = "outside_open",
                )
                ActionButton(t("Watch here"), { controller.tune(o.channel, o.userAgent, TuneOrigin.WATCH_HERE) }, tag = "outside_watch_here")
            }
        }
    }
}

/** The card's title and line for each reason (English, through t()). */
internal fun outsideText(why: Outside.Why): Pair<String, String> = when (why) {
    Outside.Why.OPENED -> t("This channel opened in another player.") to
        t("Channels are set to open in another player. Open it there again, or watch it here.")
    Outside.Why.RETURNED -> t("The other player has closed.") to
        t("Channels are set to open in another player, so this one was not started here. Open it there again, or watch it here.")
    Outside.Why.START -> t("Channels open in another player.") to
        t("Open this channel there, or watch it here.")
    Outside.Why.NO_PLAYER -> t("No other video player is installed.") to
        t("Install a video player app, or watch this channel here.")
}
