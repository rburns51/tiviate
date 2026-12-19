package app.tiviate.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.tv.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.t

/**
 * Remote-friendly text input using the TV "click to edit" pattern: the field is an ordinary focusable
 * row (so the D-pad moves freely between fields), OK starts editing and opens the keyboard, and the
 * keyboard's Next/Done key returns to D-pad navigation on the following field.
 */
@Composable
fun TvTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    tag: String? = null,
    hint: String = "",
    keyboardType: KeyboardType = KeyboardType.Uri,
    password: Boolean = false,
    /** The keyboard's action key; Search fires [onSearch] instead of moving the focus down. */
    imeAction: ImeAction = ImeAction.Next,
    onSearch: (() -> Unit)? = null,
    /** Touch devices only: a clear button while the field has text. */
    clearable: Boolean = false,
    /** Search's bar: a taller pill with bigger text and [leadingIcon] at its start. */
    pill: Boolean = false,
    leadingIcon: ImageVector? = null,
    /** Room kept free at the end, for a button laid over the field (Search's microphone). */
    endRoom: androidx.compose.ui.unit.Dp = 0.dp,
) {
    val focusManager = LocalFocusManager.current
    val shape = if (pill) Tokens.PillShape else Tokens.SmallShape
    val textSize = if (pill) 17.sp else Tokens.BodySize
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Phones and tablets: a tap goes straight into the field (the TV "OK to edit" step swallowed taps).
    val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    var editing by remember { mutableStateOf(false) }
    var rowFocused by remember { mutableStateOf(false) }
    val input = remember { FocusRequester() }
    val closeKeyboard = { keyboard?.hide(); Unit }
    val finish = {
        editing = false
        closeKeyboard()
        focusManager.moveFocus(FocusDirection.Down)
        Unit
    }
    LaunchedEffect(editing) { if (editing) runCatching { input.requestFocus() } }

    val field = @Composable { fieldModifier: Modifier ->
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = Tokens.Text, fontSize = textSize),
                cursorBrush = SolidColor(Tokens.Cyan),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (password) KeyboardType.Password else keyboardType,
                    imeAction = if (onSearch != null) ImeAction.Search else imeAction,
                    autoCorrectEnabled = false,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { finish() },
                    onDone = { finish() },
                    onSearch = { closeKeyboard(); editing = false; onSearch?.invoke() },
                ),
                modifier = fieldModifier
                    .focusRequester(input)
                    .focusProperties { canFocus = editing || touch }
                    .onFocusChanged { rowFocused = it.isFocused; if (!it.isFocused && editing) { editing = false; closeKeyboard() } }
                    .then(if (tag != null) Modifier.testTag("${tag}_input") else Modifier)
                    // While editing without the keyboard shown, Up/Down still leave the field.
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionDown -> { editing = false; focusManager.moveFocus(FocusDirection.Down) }
                            Key.DirectionUp -> { editing = false; focusManager.moveFocus(FocusDirection.Up) }
                            else -> false
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = if (pill) 16.dp else 12.dp),
                decorationBox = { inner ->
                    if (value.isEmpty() && hint.isNotEmpty()) Text(hint, maxLines = 1, style = TextStyle(color = Tokens.TextSecondary, fontSize = textSize))
                    inner()
                },
            )
    }

    // On TV the caller's modifier goes on this column: a Row weight passed in (Search) worked vertically on the field
    // inside and stretched it over the screen, hiding the results (GitHub #52, 0.8.0). Touch puts it on the field below.
    Column((if (touch) Modifier else modifier).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label.isNotEmpty()) Text(label, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
        if (touch) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            val edge = if (rowFocused) Tokens.Cyan else Tokens.TextSecondary.copy(alpha = 0.45f)
            Row(
                Modifier.fillMaxWidth()
                    .background(if (pill) Tokens.Surface else Tokens.Raised, shape)
                    .border(1.dp, edge, shape)
                    .then(if (tag != null) Modifier.testTag(tag) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // A fixed height and the caller modifier on the field itself: a RowScope weight passed in
                // would be honored by this Column on the wrong axis and stretch the row over half the
                // screen (measured on a phone), pushing the text under whatever comes next.
                // At least 52 dp: a large system font still fits (review of PR #64).
                leadingIcon?.let { Icon(it, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.padding(start = 18.dp).size(22.dp)) }
                Box(Modifier.weight(1f).heightIn(min = 52.dp), contentAlignment = Alignment.CenterStart) {
                    field(Modifier.fillMaxWidth().then(modifier))
                }
                if (endRoom > 0.dp) Spacer(Modifier.width(endRoom))
                // Clear: wipes the field at once (typing and deleting work, but a hidden caret made it look stuck).
                if (clearable && value.isNotEmpty()) Box(
                    Modifier.size(48.dp)
                        .focusProperties { canFocus = false }
                        .clickable(onClickLabel = t("Clear")) { onValueChange("") }
                        .then(if (tag != null) Modifier.testTag("${tag}_clear") else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = t("Clear"), tint = Tokens.TextSecondary, modifier = Modifier.size(22.dp))
                }
                // Paste replaces the field with the copied text (links and logins are usually copied whole).
                Box(
                    Modifier.size(48.dp)
                        .focusProperties { canFocus = false }
                        .clickable(onClickLabel = t("Paste")) {
                            val clip = context.getSystemService(android.content.ClipboardManager::class.java)
                                ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!clip.isNullOrEmpty()) {
                                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.VirtualKey)
                                onValueChange(if (password) clip else clip.trim())
                            }
                        }
                        .then(if (tag != null) Modifier.testTag("${tag}_paste") else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = t("Paste"), tint = Tokens.TextSecondary, modifier = Modifier.size(22.dp))
                }
            }
        } else {
            FocusSurface(
                onClick = { editing = true },
                modifier = Modifier.fillMaxWidth().then(if (tag != null) Modifier.testTag(tag) else Modifier),
                shape = shape,
                scale = 1f,
                // Raised, as on phones: in a dialog (Surface on Surface) an empty field didn't show at all. Search's pill
                // stands on the screen's own background, so the Surface colour shows there.
                container = if (pill) Tokens.Surface else Tokens.Raised,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leadingIcon?.let { Icon(it, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.padding(start = 20.dp).size(22.dp)) }
                    // An air mouse clicks the text itself, which takes no focus until editing: the click went nowhere (TOX3
                    // report #70). Seen first and left for the field, it starts editing as OK does.
                    Box(Modifier.weight(1f)) {
                        field(
                            Modifier.fillMaxWidth().pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    if (waitForUpOrCancellation(PointerEventPass.Initial) != null) editing = true
                                }
                            },
                        )
                    }
                    if (endRoom > 0.dp) Spacer(Modifier.width(endRoom))
                }
            }
        }
    }
}

@Composable
fun ActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    tag: String? = null,
    icon: ImageVector? = null,
    danger: Boolean = false,
) {
    val fg = when {
        primary -> Tokens.Background
        danger -> Tokens.Danger
        else -> Tokens.Text
    }
    // Minimalist buttons are shorter; on a touch screen they keep a 48 dp target.
    val touchMin = Tokens.minimal && app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    FocusSurface(
        onClick = onClick,
        modifier = modifier.then(if (touchMin) Modifier.heightIn(min = 48.dp) else Modifier).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        shape = Tokens.PillShape,
        container = if (primary) Tokens.Cyan else Tokens.Raised,
        focusedContainer = when {
            primary -> Tokens.Text
            danger -> Tokens.Danger.copy(alpha = 0.3f).compositeOver(Tokens.Raised)
            else -> Tokens.Focused
        },
    ) {
        Row(
            // Centred: a button stretched to the full width (a phone's Play) keeps its words in the middle.
            Modifier.align(Alignment.Center).padding(horizontal = if (icon != null) 16.dp else 20.dp, vertical = if (Tokens.minimal) 7.dp else 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            icon?.let { Icon(it, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp)) }
            Text(text, maxLines = 1, style = TextStyle(color = fg, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        }
    }
}

/** A list row's least height: [Tokens.RowMinHeight], but never under 48 dp on a touch screen (Minimalist rows are 40 dp on a TV). */
@Composable
fun touchRowHeight(): androidx.compose.ui.unit.Dp {
    val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
    return if (touch && Tokens.RowMinHeight < 48.dp) 48.dp else Tokens.RowMinHeight
}

/**
 * Minimalist: a row's content in the middle of its [FocusSurface]'s least height (40 dp on a TV, 48 dp on touch), so a
 * one-line label is not left at the top with the spare room under it. Classic: nothing (unchanged).
 */
fun androidx.compose.foundation.layout.BoxScope.rowCentre(): Modifier =
    if (Tokens.minimal) Modifier.align(Alignment.CenterStart) else Modifier

/** A small rounded info chip: an icon and a short text (channels, last update, account state). */
@Composable
fun InfoChip(icon: ImageVector, text: String, tint: Color = Tokens.TextSecondary) {
    Row(
        // Minimalist: plain icon and text, no filled chip.
        if (Tokens.minimal) Modifier else Modifier.background(Tokens.Raised, Tokens.PillShape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
        Text(text, maxLines = 1, style = TextStyle(color = if (tint == Tokens.TextSecondary) Tokens.Text else tint, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
    }
}

@Composable
fun ToggleRow(
    label: String, checked: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, tag: String? = null, caption: String? = null, icon: ImageVector? = null,
    /** The caption is information (a link, a time), not help: always drawn under the name, never sent to [LocalRowHelp]'s bar. */
    inlineCaption: Boolean = false,
) {
    val badge = if (Tokens.RowIcons) icon ?: LocalRowIcon.current(tag) else null
    FocusSurface(
        onClick = onToggle,
        modifier = modifier.fillMaxWidth().heightIn(min = touchRowHeight()).layoutId(GroupedRow).rowHelp(if (inlineCaption) null else caption).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        shape = Tokens.RowShape,
        container = LocalRowContainer.current ?: Tokens.Surface,
        scale = 1.01f,
    ) {
        Row(rowCentre().fillMaxWidth().padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            badge?.let { RowIcon(it) }
            RowText(label, caption, Modifier.weight(1f), inlineCaption = inlineCaption)
            Switch(checked, Modifier.semantics { stateDescription = if (checked) t("On") else t("Off") })
        }
    }
}

/**
 * Marks a list row (a setting): Settings draws consecutive rows in one rounded panel with thin lines between them
 * (design A). Elsewhere it changes nothing.
 */
object GroupedRow

/**
 * A list row's unfocused fill where the list sets one (Minimalist Settings: transparent, so the rows stand flat on the
 * screen instead of each being its own tile). Null: the row keeps its own default.
 */
val LocalRowContainer = androidx.compose.runtime.compositionLocalOf<Color?> { null }

/** The icon a row shows for its test tag (Settings gives each setting one); none elsewhere. */
val LocalRowIcon = androidx.compose.runtime.staticCompositionLocalOf<(String?) -> ImageVector?> { { null } }

/** A row's icon in a small tonal badge (design A); red for a row that deletes or turns something off. */
@Composable
fun RowIcon(icon: ImageVector, danger: Boolean = false) {
    val tint = if (danger) Tokens.Danger else Tokens.Cyan
    Box(Modifier.size(36.dp).background(tint.copy(alpha = 0.16f).compositeOver(Tokens.Surface), androidx.compose.foundation.shape.RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
    }
}

/**
 * Minimalist style on a TV: where a list shows the focused row's help line (Settings draws it in one bar under the
 * list). Null everywhere else, and then every row keeps its help line under its name, as in Classic.
 */
val LocalRowHelp = androidx.compose.runtime.compositionLocalOf<androidx.compose.runtime.MutableState<String?>?> { null }

/**
 * Reports this row's help line to [LocalRowHelp] while the row (or something in it) has the focus, also when the line
 * changes under the focus (a result such as "You have the latest version"), and takes it away when the focus leaves the
 * row or the row leaves the screen while its line is shown.
 */
@Composable
fun Modifier.rowHelp(caption: String?): Modifier {
    val help = LocalRowHelp.current ?: return this
    var focused by remember { mutableStateOf(false) }
    // Who wrote the bar's text last: a row clears it only while it is still its own, so two rows with the same help
    // line can't blank the bar for each other, whichever of them hears about the focus first.
    val token = remember { Any() }
    fun show(text: String?) { help.value = text; RowHelpOwner[help] = token }
    fun clear() { if (RowHelpOwner[help] === token) { help.value = null; RowHelpOwner.remove(help) } }
    if (focused) LaunchedEffect(caption) { show(caption) }
    androidx.compose.runtime.DisposableEffect(help) { onDispose { clear() } }
    // Cleared on the way out, so a row without a help line (a field, a button) never shows the last row's.
    return onFocusChanged {
        if (it.hasFocus) show(caption) else if (focused) clear()
        focused = it.hasFocus
    }
}

/** The row whose line each [LocalRowHelp] bar shows (see [rowHelp]); weak, so a bar gone with its screen is dropped. */
private val RowHelpOwner = java.util.WeakHashMap<androidx.compose.runtime.MutableState<String?>, Any>()

/** A setting's name, with its help line under it in the same row (Minimalist on a TV: the help line is in [LocalRowHelp]'s bar). */
@Composable
fun RowText(label: String, caption: String?, modifier: Modifier = Modifier, color: Color = Tokens.Text, inlineCaption: Boolean = false) {
    val inline = inlineCaption || LocalRowHelp.current == null
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, style = TextStyle(color = color, fontSize = Tokens.BodySize, fontWeight = if (Tokens.minimal) FontWeight.Normal else FontWeight.Medium))
        if (inline) caption?.let { Text(it, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp)) }
    }
}

/** A switch in the Material 3 shape: an outlined track and small knob when off; accent track and a knob with a tick when on. */
@Composable
fun Switch(checked: Boolean, modifier: Modifier = Modifier) {
    if (Tokens.minimal) {
        // Minimalist: a small filled track and a plain knob, no outline and no tick.
        val x by androidx.compose.animation.core.animateDpAsState(if (checked) 18.dp else 2.dp, Tokens.motion(), label = "switch")
        Box(modifier.size(width = 36.dp, height = 20.dp).background(if (checked) Tokens.Cyan else Tokens.Outline, Tokens.RoundShape), contentAlignment = Alignment.CenterStart) {
            Box(Modifier.offset(x = x).size(16.dp).background(if (checked) Tokens.Background else Tokens.TextSecondary, androidx.compose.foundation.shape.CircleShape))
        }
        return
    }
    val knobX by androidx.compose.animation.core.animateDpAsState(if (checked) 24.dp else 6.dp, Tokens.motion(), label = "switch")
    val knob by androidx.compose.animation.core.animateDpAsState(if (checked) 24.dp else 16.dp, Tokens.motion(), label = "switchKnob")
    Box(
        modifier
            .size(width = 52.dp, height = 32.dp)
            .background(if (checked) Tokens.Cyan else Tokens.Raised, Tokens.RoundShape)
            .then(if (checked) Modifier else Modifier.border(2.dp, Tokens.Outline, Tokens.RoundShape)),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = knobX)
                .size(knob)
                .background(if (checked) Tokens.Background else Tokens.TextSecondary, androidx.compose.foundation.shape.CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(14.dp))
        }
    }
}
