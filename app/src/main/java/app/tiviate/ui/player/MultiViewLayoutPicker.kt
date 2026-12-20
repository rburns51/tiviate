package app.tiviate.ui.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.coverWindow
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.delay

/**
 * Sedate TV: the multi-view layout picker. Each layout is a small drawing made from its own rectangles, a row each for
 * two, three and four channels; the current one is drawn in the accent colour with a tick. D-pad moves, OK picks,
 * Back closes. The name of the layout under the focus is written below the drawings.
 */
@Composable
internal fun MultiViewLayoutPicker(current: MultiViewLayout, onPick: (MultiViewLayout) -> Unit, onDismiss: () -> Unit) {
    val requesters = remember { MultiViewLayouts.ALL.associateWith { FocusRequester() } }
    var focused by remember { mutableStateOf(current) }
    var holdsFocus by remember { mutableStateOf(false) }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) {
        focusSoon(requesters.getValue(current))
        // A slow TV's screen behind can take the focus after the picker asked for it (as in ChoiceDialog).
        repeat(12) {
            delay(250)
            if (!holdsFocus) runCatching { requesters.getValue(current).requestFocus() }
        }
    }
    val rows = listOf(t("Two channels") to 2, t("Three channels") to 3, t("Four channels") to 4)
    val body: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 10.dp)) {
            Text(t("Layout"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            rows.forEach { (label, count) ->
                Text(label, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
                    MultiViewLayouts.ALL.filter { it.count == count }.forEach { l ->
                        LayoutThumbnail(
                            l, l == current,
                            Modifier.focusRequester(requesters.getValue(l)).onFocusChanged { if (it.isFocused) focused = l },
                        ) { onPick(l) }
                    }
                }
            }
            Text(
                t(focused.label), modifier = Modifier.testTag("multiview_layout_name"),
                style = TextStyle(color = if (focused == current) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize),
            )
        }
    }
    if (app.tiviate.ui.components.usesBottomSheets()) {
        app.tiviate.ui.components.BottomSheet(onDismiss, "multiview_layout_picker") { body() }
        return
    }
    Box(
        Modifier.fillMaxSize().then(if (Tokens.minimal) Modifier.coverWindow() else Modifier).background(Tokens.ScrimSoft).testTag("multiview_layout_picker"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.background(Tokens.Surface, Tokens.Shape).padding(if (Tokens.minimal) 16.dp else 24.dp)
                .onFocusChanged { holdsFocus = it.hasFocus }
                // The arrows stay in the picker; OK and Back close it.
                .focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Left || requestedFocusDirection == FocusDirection.Right ||
                            requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down
                        ) cancelFocusChange()
                    }
                }
                .focusGroup(),
        ) { body() }
    }
}

@Composable
private fun LayoutThumbnail(layout: MultiViewLayout, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val name = t(layout.label)
    FocusSurface(
        onClick = onClick,
        modifier = modifier.size(width = 112.dp, height = 63.dp).testTag("layout_${layout.id}")
            .semantics { contentDescription = name; selected = current },
        shape = Tokens.SmallShape,
        container = if (Tokens.minimal) Color.Transparent else Tokens.Raised,
        scale = 1.05f,
    ) {
        val tile = if (current) Tokens.Cyan else Tokens.TextSecondary
        val frame = Tokens.Outline
        val gap = Tokens.Surface
        Canvas(Modifier.fillMaxSize().padding(6.dp)) { drawLayout(layout, tile, frame, gap) }
        if (current) {
            Text(
                "✓", modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 4.dp),
                style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold),
            )
        }
    }
}

/** The screen's outline and each tile as a filled block; corner pictures get a thin gap around them so they read as on top. */
internal fun DrawScope.drawLayout(layout: MultiViewLayout, tile: Color, frame: Color, gap: Color) {
    val r = CornerRadius(2.dp.toPx())
    val inset = 1.5.dp.toPx()
    drawRoundRect(frame, cornerRadius = r, style = Stroke(1.dp.toPx()))
    layout.tiles.forEachIndexed { i, a ->
        val left = a.x * size.width + inset
        val top = a.y * size.height + inset
        val w = a.width * size.width - 2 * inset
        val h = a.height * size.height - 2 * inset
        if (layout.pip && i > 0) drawRoundRect(gap, Offset(left - inset, top - inset), Size(w + 2 * inset, h + 2 * inset), r)
        // The full picture under corner ones is drawn fainter, so the corners stand out.
        val alpha = if (layout.pip && i == 0) 0.35f else if (i == layout.audio) 0.9f else 0.6f
        drawRoundRect(tile.copy(alpha = alpha), Offset(left, top), Size(w, h), r)
    }
}
