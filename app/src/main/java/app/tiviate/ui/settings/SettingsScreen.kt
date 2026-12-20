package app.tiviate.ui.settings

import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import kotlinx.coroutines.flow.first
import app.tiviate.data.SyncProgress
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.foundation.shape.CircleShape
import app.tiviate.ui.components.InfoChip
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.foundation.layout.size
import androidx.tv.material3.Icon
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.focusable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Constraints
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import app.tiviate.ui.components.GroupedRow
import app.tiviate.ui.components.rowHelp
import app.tiviate.ui.components.rowCentre
import app.tiviate.ui.components.verticalEdgeFade
import androidx.compose.ui.zIndex
import app.tiviate.ui.player.tryFocus
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.aspectRatio
import app.tiviate.ui.player.backgroundWithHole
import kotlinx.coroutines.flow.map
import androidx.tv.material3.Text
import app.tiviate.BuildConfig
import app.tiviate.core.xtream.XtreamAccount
import app.tiviate.core.xtream.XtreamUrls
import app.tiviate.data.AppSettings
import app.tiviate.data.BufferPreset
import app.tiviate.data.ChannelSort
import app.tiviate.data.DisplayMode
import app.tiviate.data.OpenOn
import app.tiviate.data.GuideHighlight
import app.tiviate.AutoStart
import app.tiviate.data.UpDownMode
import app.tiviate.data.sync.SyncScheduler
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.theme.Tokens
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.ts
import app.tiviate.ui.tf
import app.tiviate.ui.tfs
import app.tiviate.ui.ts
import app.tiviate.data.Parental
import app.tiviate.ui.components.PinDialog

internal enum class Section(val tag: String, val english: String, val icon: ImageVector) {
    GENERAL("section_general", "General", Icons.Rounded.Tune),
    PLAYLISTS("section_playlists", "Playlists", Icons.Rounded.PlaylistPlay),
    GUIDE("section_guide", "TV guide", Icons.Rounded.CalendarMonth),
    SPORTS("section_sports", "Sports", Icons.Rounded.SportsSoccer),
    APPEARANCE("section_appearance", "Appearance", Icons.Rounded.Palette),
    PLAYER("section_player", "Playback", Icons.Rounded.PlayCircle),
    REMOTE("section_remote", "Remote control", Icons.Rounded.SettingsRemote),
    RECORDING("section_recording", "Recording", Icons.Rounded.FiberManualRecord),
    PARENTAL("section_parental", "Parental control", Icons.Rounded.Lock),
    PROFILES("section_profiles", "Profiles", Icons.Rounded.People),
    API_KEYS("section_api_keys", "API keys", Icons.Rounded.Key),
    /** Sedate TV only. */
    ACCOUNT("section_account", "Account", Icons.Rounded.Person),
    SYNC("section_sync", "Sync", Icons.Rounded.Sync),
    OTHER("section_other", "Other", Icons.Rounded.MoreHoriz),
    ABOUT("section_about", "About", Icons.Rounded.Info),
    /** Sedate TV only: its own categories (the rest of its eight reuse the entries above). See SedateSettings.kt. */
    CHANNELS("section_channels", "Channels & Guide", Icons.Rounded.LiveTv),
    ACCOUNT_SYNC("section_account_sync", "Account, Sync & Backup", Icons.Rounded.Sync);

    /** Looked up each time, so a language change shows at once. */
    // Sedate TV (ui-fix): "Recording" is also the status of a recording under way, so this section has its own key.
    val label: String get() = if (this == RECORDING) sectionLabel(RECORDING_SECTION_KEY, english) else t(english)

    companion object {
        /** The sections to show: Account belongs to Sedate TV's builds. */
        val shown: List<Section> get() = if (BuildConfig.SEDATE) SEDATE_SECTIONS else entries.filter { it != ACCOUNT && it != CHANNELS && it != ACCOUNT_SYNC }
    }
}

/**
 * Two-pane settings: sections on the left drive the content on the right. On a phone (narrower than
 * 600 dp) it is two pages instead: the list of sections, then the chosen section full width.
 */
@Composable
fun SettingsScreen(playInSettings: Boolean) {
    val graph = LocalGraph.current
    // [playInSettings] comes from AppRoot, which already has it: read here, the first frame said "off" while AppRoot had
    // stopped drawing the background, so the video showed through Settings for a moment (Reddit, Cool_Preference4053).
    val current by graph.player.current.collectAsStateWithLifecycle()
    var videoRect by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    val withVideo = playInSettings && current != null
    androidx.compose.foundation.layout.BoxWithConstraints(
        // With the channel playing, Settings paints its own background around the picture (AppRoot leaves it see-through).
        Modifier.fillMaxSize().then(if (playInSettings) Modifier.backgroundWithHole(Tokens.Background, { videoRect.takeIf { withVideo } }) else Modifier),
    ) {
        val video: (@Composable (Modifier) -> Unit)? = if (!withVideo) null else { m ->
            app.tiviate.ui.player.VideoSlot(app.tiviate.data.DisplayMode.FIT, 100, m.testTag("settings_video"), onBounds = { videoRect = it })
        }
        if (maxWidth < 600.dp) PhoneSettings() else TwoPaneSettings(video)
    }
}

/** The section the viewer had open last: Settings reopens where they left it, focus included. */
internal object SettingsMemory {
    var section: Section = Section.shown.first()
    /** Phones: open [section] at once (a hint elsewhere sent the viewer here), not the list. */
    var jump = false
    /**
     * Phones: the section open while the viewer went to a page from it (GitHub #116: Back, Save or Cancel on Edit
     * playlist came back to the Settings list, not to Playlists). Back from the section clears it.
     */
    var phoneOpen: Section? = null
    /** The playlist whose Edit row the focus goes back to when Settings returns from Edit playlist. */
    var editedPlaylist: Long? = null
    /** The row (its key) that opened a page (Add playlist, Option cards, Remote buttons): the focus goes back to it. */
    var openedFrom: String? = null
}

/**
 * A row that opens a page from Settings: back from that page (Back, Save or Cancel), the focus returns to this row
 * instead of the section list (TV), as Edit playlist's row does. Its onClick sets [SettingsMemory.openedFrom] to [key].
 */
@Composable
internal fun pageRow(key: String): Modifier {
    val row = remember { FocusRequester() }
    val inView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val tv = LocalFormFactor.current == FormFactor.TV
    LaunchedEffect(key) {
        if (tv && SettingsMemory.openedFrom == key) {
            SettingsMemory.openedFrom = null
            refocusRow(row)
            // The list can settle at its top after the focus lands (a row low in a long section): show the row.
            repeat(3) { kotlinx.coroutines.delay(120); runCatching { inView.bringIntoView() } }
        }
    }
    return Modifier.focusRequester(row).bringIntoViewRequester(inView)
}

/** Settings opens on API keys: the films' "free TMDB key" hint (sofiane, 11 Dec: TMDB was there but hard to find). */
fun settingsOnApiKeys() {
    SettingsMemory.section = if (BuildConfig.SEDATE) sedateOpenApiKeys() else Section.API_KEYS
    SettingsMemory.jump = true
}

@Composable
private fun TwoPaneSettings(video: (@Composable (Modifier) -> Unit)? = null) {
    var section by remember { mutableStateOf(SettingsMemory.section) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }

    val minimal = Tokens.minimal
    // Minimalist on a TV: the focused row's help line sits in one bar under the list (rows show only their names).
    // A fresh state per section, so a help line never outlives the section it came from.
    // Sedate TV: the bar in Classic too, so a row's help shows as the focus lands on it and the rows never move.
    val help = if ((minimal || BuildConfig.SEDATE) && LocalFormFactor.current == FormFactor.TV) remember(section) { mutableStateOf<String?>(null) } else null

    // Sedate TV (round 6, SettingsNav): the page follows the focus on the list, opens at its top, Right lands on its first
    // safe row, and Back goes up one level at a time (a row's Back used to leave Settings).
    val sedateNav = BuildConfig.SEDATE
    val navScope = rememberCoroutineScope()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val pageScroll = remember(section, SedateNav.page) { androidx.compose.foundation.ScrollState(0) }
    val destructive = remember { DestructiveFocus() }
    var focusInPage by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = sedateNav && SettingsNav.back(SettingsNav.level(focusInPage, SedateNav.page != null)) == SettingsNav.Level.LIST) {
        first.tryFocus()
    }

    // Scrolling lists reach the screen's bottom edge; a padding around them would slice rows off part-way up (see SectionColumn).
    Row(Modifier.fillMaxSize().padding(horizontal = Tokens.SafeMargin).testTag("settings_screen"), horizontalArrangement = Arrangement.spacedBy(if (minimal) 20.dp else 24.dp)) {
        Column(Modifier.width(if (minimal) 208.dp else 232.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t("Settings"), style = BigTitle, modifier = Modifier.padding(start = 10.dp, top = if (minimal) 16.dp else 20.dp, bottom = if (minimal) 8.dp else 14.dp))
            SectionList(section, first, Modifier.weight(1f), spacing = if (minimal) 2.dp else 4.dp, previewOnFocus = sedateNav) { section = it; SettingsMemory.section = it; SedateNav.close() }
            video?.invoke(Modifier.padding(bottom = 20.dp).fillMaxWidth().aspectRatio(16f / 9f))
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Text(sedatePageTitle(section) ?: section.label, style = BigTitle, modifier = Modifier.padding(start = 4.dp, top = if (minimal) 16.dp else 20.dp, bottom = if (minimal) 8.dp else 12.dp))
            // One tree for both styles: switching Appearance > Style keeps the section's rows (and the focus on Style)
            // instead of building them again. Classic provides null, which is the default: nothing changes there.
            // Minimalist: drawn over the help bar, so a dialog's scrim (see coverWindow) dims the whole screen.
            // Sedate TV (ui-fix): Right from the section list lands on the section's first row, not the row level with it.
            val content = remember { FocusRequester() }
            // Sedate TV (round 6): a page opened inside a category (API Keys) takes the focus; it stayed on the category list.
            if (sedateNav) LaunchedEffect(SedateNav.page) {
                if (SedateNav.page != null) { androidx.compose.runtime.withFrameNanos { }; androidx.compose.runtime.withFrameNanos { }; enterPage(content, destructive, focusManager) }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().then(if (help != null) Modifier.zIndex(1f) else Modifier)
                    .focusProperties {
                        onEnter = {
                            if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right) {
                                if (sedateNav && pageScroll.value > 0) {
                                    // Sedate TV (round 6): to the top first, then the first row (entered from the top).
                                    cancelFocusChange()
                                    navScope.launch { pageScroll.scrollTo(0); androidx.compose.runtime.withFrameNanos { }; enterPage(content, destructive, focusManager) }
                                } else if (sedateNav) {
                                    firstRowOf(content)
                                    navScope.launch { androidx.compose.runtime.withFrameNanos { }; skipDestructive(destructive, focusManager) }
                                } else firstRowOf(content)
                            }
                        }
                    }
                    .then(if (sedateNav) Modifier.onFocusChanged { focusInPage = it.hasFocus } else Modifier)
                    .focusGroup(),
            ) {
                Box(Modifier.focusRequester(content).focusGroup()) {
                    androidx.compose.runtime.CompositionLocalProvider(
                        app.tiviate.ui.components.LocalRowHelp provides help,
                        LocalPageScroll provides (if (sedateNav) pageScroll else null),
                        LocalDestructiveFocus provides (if (sedateNav) destructive else null),
                    ) {
                        // Sedate TV (round 6): a page of its own per category, so nothing of the page before (its scroll) carries over.
                        androidx.compose.runtime.key(if (sedateNav) section else Unit) { SectionContent(section) }
                    }
                }
            }
            if (help != null) HelpBar(help.value)
        }
    }
}

/**
 * Minimalist on a TV: the focused row's help line, in a fixed bar of three lines under the section (empty, and without
 * its line, when it has none). Its height follows the font size, so a long help line never clips.
 */
@Composable
private fun HelpBar(text: String?) {
    val lineHeight = 17.sp
    val shown = !text.isNullOrEmpty()
    val height = with(androidx.compose.ui.platform.LocalDensity.current) { (lineHeight * 3).toDp() }
    Box(
        Modifier.fillMaxWidth()
            .drawBehind { if (shown) drawLine(Tokens.Outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .padding(start = Tokens.RowPadH, end = Tokens.RowPadH, top = 8.dp, bottom = 14.dp)
            .height(height)
            .testTag("settings_help"),
    ) {
        // Sedate TV: a screen reader says the help once, as it appears for the focused row (the row itself no longer holds it).
        if (!text.isNullOrEmpty()) Text(text, if (BuildConfig.SEDATE) Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite } else Modifier, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = lineHeight))
    }
}

/**
 * Minimalist on a TV: reports this row's help line to the bar while the row has the focus, also when the line changes
 * under the focus (a result such as "You have the latest version"), and takes it away when the focus leaves the row.
 * Elsewhere it changes nothing (the help line stays under the row's name).
 */
@Composable
internal fun Modifier.settingHelp(caption: String?): Modifier = rowHelp(caption)

/** A setting's name and help line where nothing takes the focus: the help line always stays under the name. */
@Composable
private fun InlineRowText(label: String, caption: String?, modifier: Modifier = Modifier, color: Color = Tokens.Text) {
    androidx.compose.runtime.CompositionLocalProvider(app.tiviate.ui.components.LocalRowHelp provides null) {
        app.tiviate.ui.components.RowText(label, caption, modifier, color)
    }
}

/**
 * Least height of a settings row: [Tokens.RowMinHeight], but never under 48 dp on a touch screen in Minimalist
 * (Classic's 56 dp is already more).
 */
@Composable
private fun rowMinHeight(): androidx.compose.ui.unit.Dp =
    if (Tokens.minimal && LocalFormFactor.current != FormFactor.TV) 48.dp else Tokens.RowMinHeight

/** Classic: a rounded Surface panel. Minimalist: no panel, only a thin line above. */
private fun Modifier.infoPanel(shape: androidx.compose.ui.graphics.Shape = AboutPanel): Modifier =
    if (Tokens.minimal) drawBehind { drawLine(Tokens.Outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
    else background(Tokens.Surface, shape)

/** Page titles in Settings (design A): big and bold, like the welcome screen's. */
private val ClassicTitle = TextStyle(color = Tokens.Text, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp)
/** Minimalist: a smaller, plainer title. */
private val MinimalTitle = TextStyle(color = Tokens.Text, fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
private val BigTitle: TextStyle get() = if (Tokens.minimal) MinimalTitle else ClassicTitle

/**
 * Phones: what a section's scroll starts with (its big title, so the title scrolls away with the rows instead of
 * standing above them), set by [PhoneSettings] and read by [SectionColumn].
 */
private val LocalSectionTop = androidx.compose.runtime.compositionLocalOf<(@Composable () -> Unit)?> { null }


/**
 * Phones: the sections as tiles; a tap opens one full width, Back (or the edge swipe) returns. The big title scrolls
 * with the page; on a section a small bar keeps Back in reach and takes the section's name once the big title has gone
 * under it (a fixed header took a fifth of the screen and cut the rows off flat below it).
 */
@Composable
private fun PhoneSettings() {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SettingsMemory.section.takeIf { SettingsMemory.jump } ?: SettingsMemory.phoneOpen) }
    SettingsMemory.jump = false
    androidx.compose.runtime.SideEffect { SettingsMemory.phoneOpen = open }
    androidx.activity.compose.BackHandler(enabled = open != null) { open = null; SedateNav.close() }
    val s = open
    var barBottom by remember { mutableStateOf(0f) }
    var titleGone by remember(s) { mutableStateOf(false) }
    val bigTitle = @Composable { text: String ->
        Text(
            text, style = if (Tokens.minimal) BigTitle.copy(fontSize = 26.sp, lineHeight = 30.sp) else BigTitle.copy(fontSize = 34.sp, lineHeight = 38.sp),
            modifier = Modifier.padding(start = 4.dp, top = if (s == null) 12.dp else 4.dp, bottom = 10.dp)
                .onGloballyPositioned { titleGone = it.positionInRoot().y + it.size.height < barBottom },
        )
    }
    Column(Modifier.fillMaxSize().testTag("settings_screen")) {
    Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp)) {
        if (s == null) {
            // Remembered for the wide layout too, so turning the phone sideways keeps this section open.
            SectionTiles(Modifier.weight(1f), header = { bigTitle(t("Settings")) }) { open = it; SettingsMemory.section = it }
        } else {
            val shown by androidx.compose.animation.core.animateFloatAsState(if (titleGone) 1f else 0f, label = "bar title")
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)
                    .onGloballyPositioned { barBottom = it.positionInRoot().y + it.size.height }
                    // A thin line under the bar once the rows go under it.
                    .drawBehind { if (shown > 0f) drawLine(Tokens.Outline.copy(alpha = shown), Offset(0f, size.height + 6.dp.toPx()), Offset(size.width, size.height + 6.dp.toPx()), 1.dp.toPx()) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                FocusSurface(onClick = { open = null }, container = Tokens.Surface, shape = CircleShape, scale = 1f, modifier = Modifier.size(44.dp).testTag("settings_back")) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = t("Back"), tint = Tokens.Text, modifier = Modifier.size(22.dp))
                    }
                }
                Text(
                    sedatePageTitle(s) ?: s.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.graphicsLayer { alpha = shown },
                    style = TextStyle(color = Tokens.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
                androidx.compose.runtime.CompositionLocalProvider(LocalSectionTop provides { bigTitle(sedatePageTitle(s) ?: s.label) }) { SectionContent(s) }
            }
        }
    }
        // The tabs stay at the foot (owner, 15 Dec); out of the way while the keyboard is up (API keys, the guide's links).
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        if (!androidx.compose.foundation.layout.WindowInsets.isImeVisible) app.tiviate.ui.phone.PhoneBottomBar(app.tiviate.ui.phone.PhoneTab.SETTINGS)
    }
}

/** The sections; the list scrolls, so on a short screen (a TV, larger text) the last ones come into view too. */
@Composable
private fun SectionList(selectedSection: Section?, first: FocusRequester, modifier: Modifier, spacing: androidx.compose.ui.unit.Dp, previewOnFocus: Boolean = false, onPick: (Section) -> Unit) {
    val scroll = androidx.compose.foundation.rememberScrollState()
    Column(
        modifier
            // Minimalist: sections cut by the list's edge fade out instead of ending mid-letter.
            .then(if (Tokens.minimal) Modifier.verticalEdgeFade(scroll) else Modifier)
            // Back from a section's settings, focus returns to that section, not the one beside the row it left (Reddit,
            // Cool_Preference4053, 7 Dec 2026: Left from General's settings landed on Profiles).
            .then(if (selectedSection == null) Modifier else Modifier.focusProperties { onEnter = { first.requestFocus() } }.focusGroup())
            .verticalScroll(scroll)
            // Inside the scroll: room for the focused row's zoom and ring, which the scroll's clip would cut flat (and for the gesture bar).
            .padding(top = 6.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
            Section.shown.forEachIndexed { i, s ->
                val selected = s == selectedSection
                FocusSurface(
                    onClick = { onPick(s) },
                    // Focus lands on the section in use, so re-entering Settings keeps the viewer's place.
                    modifier = (if (s == selectedSection || (selectedSection == null && i == 0)) Modifier.focusRequester(first) else Modifier).fillMaxWidth().testTag(s.tag)
                        // Sedate TV (round 6): the page follows the focus (SettingsNav.pageFor); OK is not needed to see it.
                        .then(if (previewOnFocus) Modifier.onFocusChanged { if (it.isFocused && s != selectedSection) onPick(s) } else Modifier),
                    container = if (selected) Tokens.Selected else Color.Transparent,
                    shape = Tokens.PillShape,
                    scale = 1.02f,
                ) {
                    if (Tokens.minimal) {
                        // Minimalist: a compact line of text, no badge; the open section is accent text on the tinted fill.
                        // At least 48 dp on a touch screen (a tablet's two-pane Settings).
                        Row(Modifier.heightIn(min = if (LocalFormFactor.current != FormFactor.TV) 48.dp else 36.dp * app.tiviate.ui.theme.ThemeState.fontScale.coerceAtLeast(1f)).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(s.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal))
                        }
                    } else {
                    Row(Modifier.padding(start = 6.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionBadge(s, selected, 28.dp)
                        Text(s.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium))
                    }
                    }
                }
            }
    }
}

/** A section's icon in a tonal badge; the open (or lit) section's badge is a filled circle. */
@Composable
private fun SectionBadge(s: Section, lit: Boolean, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).background(
            if (lit) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface),
            if (lit) CircleShape else RoundedCornerShape(size / 3),
        ),
        contentAlignment = Alignment.Center,
    ) { Icon(s.icon, contentDescription = null, tint = if (lit) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(size * 0.56f)) }
}

/** Phones (design B): the sections as tiles, two a row, each with its current value or what it holds. */
@Composable
private fun SectionTiles(modifier: Modifier, header: @Composable () -> Unit = {}, onPick: (Section) -> Unit) {
    val graph = LocalGraph.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val minimal = Tokens.minimal
    val gap = if (minimal) 6.dp else 10.dp
    Column(modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(gap)) {
        header()
        Section.shown.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                pair.forEach { s ->
                    // Minimalist: a lower, square-ish tile with only the name and its value (no badge).
                    FocusSurface(onClick = { onPick(s) }, modifier = Modifier.weight(1f).height(if (minimal) 64.dp else 104.dp).testTag(s.tag), shape = if (minimal) Tokens.Shape else RoundedCornerShape(22.dp), scale = 1f) {
                        Column(Modifier.fillMaxSize().padding(if (minimal) 12.dp else 14.dp), verticalArrangement = if (minimal) Arrangement.Center else Arrangement.SpaceBetween) {
                            if (Tokens.RowIcons) SectionBadge(s, lit = s == Section.shown.first(), size = 36.dp)
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text(s.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = 15.5.sp, fontWeight = if (minimal) FontWeight.SemiBold else FontWeight.Bold))
                                sectionSummary(s, settings)?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = 12.sp)) }
                            }
                        }
                    }
                }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

/** A tile's second line: the section's current value where one says it all, else what it holds (texts already translated). */
private fun sectionSummary(s: Section, settings: AppSettings): String? = when (s) {
    Section.GENERAL -> settings.language?.let { tag -> app.tiviate.ui.I18n.LANGUAGES.firstOrNull { it.first == tag }?.second } ?: t("TV's language")
    Section.GUIDE -> ts("TV guide sources", "section_tile_guide")
    Section.SPORTS -> if (settings.showSports) t("On") else t("Off")
    Section.APPEARANCE -> settings.accent.label
    Section.PLAYER -> settings.bufferPreset.label
    Section.PROFILES -> if (settings.profiles) t("On") else t("Off")
    Section.SYNC -> ts("Sync between devices", "section_tile_sync")
    Section.OTHER -> t("Recent channels")
    Section.ABOUT -> BuildConfig.VERSION_NAME
    Section.CHANNELS -> t("TV guide sources")
    Section.ACCOUNT_SYNC -> ts("Sync between devices", "section_list")
    else -> null
}

@Composable
private fun SectionContent(section: Section) {
            // Sedate TV: its eight categories are put together from the sections below (SedateSettings.kt).
            if (BuildConfig.SEDATE) { SedateSectionContent(section); return }
            when (section) {
                Section.GENERAL -> GeneralSection()
                Section.PLAYLISTS -> PlaylistsSection()
                Section.GUIDE -> GuideSection()
                Section.SPORTS -> SportsSection()
                Section.APPEARANCE -> AppearanceSection()
                Section.PLAYER -> PlayerSection()
                Section.REMOTE -> RemoteSection()
                Section.RECORDING -> RecordingSection()
                Section.PARENTAL -> ParentalSection()
                Section.PROFILES -> ProfilesSection()
                Section.API_KEYS -> ApiKeysSection()
                Section.ACCOUNT -> AccountSection()
                Section.SYNC -> SyncSection()
                Section.OTHER -> OtherSection()
                Section.ABOUT -> AboutSection()
                Section.CHANNELS, Section.ACCOUNT_SYNC -> Unit // Sedate TV's own, handled above
            }
}

/**
 * Household profiles (off by default): each person's own favourites, recent channels, Continue watching, My list and
 * teams; a kids profile sees only the groups chosen for it, and leaving it needs the PIN.
 */
@Composable
internal fun ProfilesSection() {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val profiles by graph.profiles.observe().collectAsStateWithLifecycle(emptyList())
    var naming by remember { mutableStateOf<Boolean?>(null) } // a new profile: true = for kids
    var acting by remember { mutableStateOf<app.tiviate.data.db.ProfileEntity?>(null) }
    var renaming by remember { mutableStateOf<app.tiviate.data.db.ProfileEntity?>(null) }
    var choosing by remember { mutableStateOf<app.tiviate.data.db.ProfileEntity?>(null) }
    // Back from the profile's menu (or its groups): the focus returns to that profile's row.
    val profileRows = remember { mutableMapOf<Long, FocusRequester>() }
    var backToProfile by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(backToProfile) { backToProfile?.let { id -> profileRows[id]?.let { refocusRow(it) }; backToProfile = null } }
    // The PIN first (switching to a profile that asks for it, or no longer asking): then [pinThen].
    var pinThen by remember { mutableStateOf<(() -> Unit)?>(null) }
    pinThen?.let { then ->
        SettingsOverlay {
        PinDialog(t("Enter the PIN"), onPin = { pin -> app.tiviate.data.Parental.matches(settings, pin).also { if (it) { pinThen = null; then() } } }, onCancel = { pinThen = null })
        }
        return
    }
    SectionColumn {
        ToggleRow(t("Profiles"), settings.profiles, {
            scope.launch { if (settings.profiles) graph.profiles.disable() else graph.profiles.enable(t("Me")) }
        }, tag = "setting_profiles", caption = t("Everyone who watches gets their own favourites, recent channels, Continue watching, My list and teams; Tiviate asks who's watching when it starts. A kids profile shows only the groups you choose, and leaving it needs the PIN."))
        if (settings.profiles) {
            profiles.forEach { p ->
                val pinned = settings.pinHash != null && p.id.toString() in settings.lockedProfiles
                val note = listOfNotNull(t("Kids").takeIf { p.kids }, t("PIN").takeIf { pinned }, t("Watching").takeIf { p.id == settings.activeProfileId }).joinToString(" · ")
                ValueRow(p.name, note, "setting_profile_${p.id}", modifier = Modifier.focusRequester(profileRows.getOrPut(p.id) { FocusRequester() })) { acting = p }
            }
            NavRow(t("Add profile"), { naming = false }, tag = "setting_add_profile")
            NavRow(t("Add kids profile"), {
                if (settings.pinHash == null) android.widget.Toast.makeText(context, t("Set a PIN first: Settings → Parental control"), android.widget.Toast.LENGTH_LONG).show()
                else naming = true
            }, tag = "setting_add_kids_profile")
        }
    }
    SettingsOverlay {
    naming?.let { kids ->
        app.tiviate.ui.organise.TextInputDialog(if (kids) t("Add kids profile") else t("Add profile"), t("Name"), "", onSave = { name ->
            naming = null
            scope.launch {
                val id = graph.profiles.add(name.trim().ifEmpty { t("Profile") }, kids, emptySet())
                if (kids) choosing = graph.db.profiles().get(id)
            }
        }, onCancel = { naming = null }, tag = "profile_name_dialog")
    }
    renaming?.let { p ->
        app.tiviate.ui.organise.TextInputDialog(t("Rename profile"), t("Name"), p.name, onSave = { name ->
            renaming = null
            scope.launch { graph.profiles.rename(p.id, name.trim().ifEmpty { p.name }) }
        }, onCancel = { renaming = null }, tag = "profile_name_dialog")
    }
    acting?.let { p ->
        val watching = p.id == settings.activeProfileId
        app.tiviate.ui.player.ChoiceDialog(
            p.name,
            buildList {
                if (!watching) add(app.tiviate.ui.player.Choice(t("Watch as this profile"), false) {
                    acting = null
                    val switch = { graph.appScope.launch { app.tiviate.ui.profiles.switchProfile(graph, p) }; Unit }
                    val active = profiles.firstOrNull { it.id == settings.activeProfileId }
                    if (app.tiviate.data.Profiles.needsPin(settings, active, p)) pinThen = switch else switch()
                })
                // A grown-up profile that asks for the PIN before anyone switches to it.
                if (!p.kids) {
                    val pinned = p.id.toString() in settings.lockedProfiles
                    add(app.tiviate.ui.player.Choice(if (pinned) t("Remove the PIN") else t("Ask for the PIN"), false) {
                        acting = null
                        val change = { scope.launch { graph.settings.update { it.copy(lockedProfiles = if (pinned) it.lockedProfiles - p.id.toString() else it.lockedProfiles + p.id.toString()) } }; Unit }
                        when {
                            settings.pinHash == null -> android.widget.Toast.makeText(context, t("Set a PIN first: Settings → Parental control"), android.widget.Toast.LENGTH_LONG).show()
                            pinned -> pinThen = change
                            else -> change()
                        }
                    })
                }
                add(app.tiviate.ui.player.Choice(t("Rename"), false) { acting = null; renaming = p })
                if (p.kids) add(app.tiviate.ui.player.Choice(t("Choose groups"), false) { acting = null; choosing = p })
                if (!watching) add(app.tiviate.ui.player.Choice(t("Delete"), false) { acting = null; scope.launch { graph.profiles.delete(p.id) } })
            },
            tag = "profile_menu", onDismiss = { acting = null; backToProfile = p.id },
        )
        androidx.activity.compose.BackHandler { acting = null; backToProfile = p.id }
    }
    choosing?.let { p -> KidsGroupsDialog(p, onDone = { choosing = null; backToProfile = p.id }) }
    }
}

/** Focus back on the row that opened a picker once it is on screen again (the closed picker left it to the section list). */
private suspend fun refocusRow(row: FocusRequester) {
    repeat(30) { if (row.tryFocus()) return; kotlinx.coroutines.delay(16) }
}

/** Choose countries: the groups of the countries left out are hidden (and shown again when picked); groups with no country stay. */
@Composable
private fun CountriesDialog(playlistId: Long, countries: Map<String, List<String>>, onDone: () -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val groups by produceState(emptyList<app.tiviate.data.db.GroupRow>(), playlistId) { value = graph.channels.allGroups(playlistId).first() }
    var picked by remember(groups) { mutableStateOf(countries.filterValues { names -> groups.any { it.name in names && !it.hidden } }.keys) }
    app.tiviate.ui.player.ChoiceDialog(
        t("Choose countries"),
        listOf(app.tiviate.ui.player.Choice(tfs("Done (%d chosen)", "countries", picked.size), false) {
            scope.launch {
                countries.forEach { (country, names) -> graph.channels.setGroupsHidden(playlistId, names, hidden = country !in picked) }
                onDone()
            }
        }) + countries.keys.sorted().map { c ->
            app.tiviate.ui.player.Choice(tf("%s · %d groups", c, countries.getValue(c).size), c in picked) { picked = if (c in picked) picked - c else picked + c }
        },
        message = t("The groups of the countries you leave out are hidden. Groups without a country stay as they are."),
        tag = "countries_dialog", onDismiss = onDone,
    )
    androidx.activity.compose.BackHandler { onDone() }
}

/** A kids profile's groups, from every playlist that is on: OK adds or removes one, Done keeps them. */
@Composable
private fun KidsGroupsDialog(profile: app.tiviate.data.db.ProfileEntity, onDone: () -> Unit) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    var picked by remember(profile.id) { mutableStateOf(app.tiviate.data.Profiles.decode(profile.allowed)) }
    val groups by produceState(emptyList<Pair<String, String>>()) {
        val playlists = graph.playlists.playlists.first().filter { it.enabled }
        value = playlists.flatMap { pl ->
            graph.db.profiles().groups(pl.id).map { g -> app.tiviate.data.Profiles.groupKey(pl.id, g) to if (playlists.size > 1) "${pl.name} · $g" else g }
        }
    }
    app.tiviate.ui.player.ChoiceDialog(
        tf("Groups for %s", profile.name),
        listOf(app.tiviate.ui.player.Choice(tfs("Done (%d chosen)", "kids_groups", picked.size), false) {
            scope.launch { graph.profiles.setAllowed(profile.id, picked); onDone() }
        }) + groups.map { (key, label) ->
            app.tiviate.ui.player.Choice(label, key in picked) { picked = if (key in picked) picked - key else picked + key }
        },
        empty = t("Loading channels…"), tag = "kids_groups", onDismiss = onDone,
    )
    androidx.activity.compose.BackHandler { onDone() }
}

/**
 * The viewer's own free keys for Movies & Series extras: TMDB, OMDb, OpenSubtitles. Saved as typed, shown as dots,
 * checked with a request that costs nothing; a guide says how to get each one.
 */
@Composable
internal fun ApiKeysSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var tmdb by remember(settings.tmdbKey) { mutableStateOf(settings.tmdbKey.orEmpty()) }
    var omdb by remember(settings.omdbKey) { mutableStateOf(settings.omdbKey.orEmpty()) }
    var openSubtitles by remember(settings.openSubtitlesKey) { mutableStateOf(settings.openSubtitlesKey.orEmpty()) }
    var results by remember { mutableStateOf<Map<app.tiviate.data.MetaRepository.Service, app.tiviate.data.MetaRepository.KeyCheck>>(emptyMap()) }
    var checking by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    // Sedate TV: the viewer's own OpenRouter key and model, for Smart Match in Search.
    var openRouter by remember(settings.openRouterKey) { mutableStateOf(settings.openRouterKey.orEmpty()) }
    var smartModel by remember(settings.smartModel) { mutableStateOf(settings.smartModel ?: app.tiviate.data.SMART_MODEL) }
    var smartResult by remember { mutableStateOf<app.tiviate.data.MetaRepository.KeyCheck?>(null) }
    SectionColumn {
        Caption(t("Optional. With your own free keys, Movies & Series add IMDb and Rotten Tomatoes ratings, cast, Top 10 today, Because you watched and subtitles from the internet. Without keys, Tiviate shows what your provider sends."))
        NavRow(if (guide) t("Hide the guide") else t("How to get the keys"), { guide = !guide }, tag = "apikeys_guide")
        if (guide) ApiKeysGuide()
        // Long keys are easier to paste on a phone.
        if (LocalFormFactor.current == FormFactor.TV) {
            app.tiviate.ui.components.PhonePanel(app.tiviate.data.PhoneLink.Form.KEYS, { f ->
                fun given(name: String) = f[name]?.trim()?.ifEmpty { null }
                graph.settings.update { it.copy(tmdbKey = given("tmdb") ?: it.tmdbKey, omdbKey = given("omdb") ?: it.omdbKey, openSubtitlesKey = given("opensubtitles") ?: it.openSubtitlesKey, openRouterKey = given("openrouter") ?: it.openRouterKey) }
                if (app.tiviate.BuildConfig.SEDATE) smartResult = graph.smart.check()
                checking = true
                results = app.tiviate.data.MetaRepository.Service.entries.associateWith { graph.meta.check(it) }
                checking = false
            }, Modifier.fillMaxWidth())
        }
        val services = app.tiviate.data.MetaRepository.Service.entries
        listOf(
            Triple("TMDB", t("Descriptions, pictures, cast, Top 10 and recommendations"), tmdb to { v: String -> tmdb = v }),
            Triple("OMDb", t("IMDb and Rotten Tomatoes ratings (with TMDB)"), omdb to { v: String -> omdb = v }),
            Triple("OpenSubtitles", t("Subtitles from the internet in the film player"), openSubtitles to { v: String -> openSubtitles = v }),
        ).forEachIndexed { i, (name, what, field) ->
            val service = services[i]
            // Design A: one panel per key: what it adds and its state on top, the field under them.
            // Minimalist: no panel, a thin line above each key.
            Column(Modifier.fillMaxWidth().infoPanel(RoundedCornerShape(24.dp)).padding(horizontal = Tokens.RowPadH, vertical = if (Tokens.minimal) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    InlineRowText(name, what, Modifier.weight(1f))
                    results[service]?.let { r ->
                        val (text, color) = when (r) {
                            app.tiviate.data.MetaRepository.KeyCheck.Works -> t("Key works") to Tokens.Cyan
                            app.tiviate.data.MetaRepository.KeyCheck.Rejected -> t("Key not accepted") to Tokens.Danger
                            app.tiviate.data.MetaRepository.KeyCheck.Missing -> t("No key") to Tokens.TextSecondary
                            is app.tiviate.data.MetaRepository.KeyCheck.Failed -> tfs("Couldn't check: %s", "api_key_service", r.message) to Tokens.Danger
                        }
                        StatePill(text, color, "apikeys_result_${service.name.lowercase()}")
                    }
                }
                TvTextField(ts("Paste or type the key", "api_key_service"), field.first, field.second, tag = "apikeys_${service.name.lowercase()}", hint = name, password = true)
            }
        }
        if (app.tiviate.BuildConfig.SEDATE) {
            Column(Modifier.fillMaxWidth().infoPanel(RoundedCornerShape(24.dp)).padding(horizontal = Tokens.RowPadH, vertical = if (Tokens.minimal) 10.dp else 14.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    InlineRowText("OpenRouter", t("Smart Match in Search: type loose words and an AI model finds the channel or programme. Search shows it only with a key saved."), Modifier.weight(1f))
                    smartResult?.let { r ->
                        val (text, color) = when (r) {
                            app.tiviate.data.MetaRepository.KeyCheck.Works -> t("Key works") to Tokens.Cyan
                            app.tiviate.data.MetaRepository.KeyCheck.Rejected -> t("Key not accepted") to Tokens.Danger
                            app.tiviate.data.MetaRepository.KeyCheck.Missing -> t("No key") to Tokens.TextSecondary
                            is app.tiviate.data.MetaRepository.KeyCheck.Failed -> tf("Couldn't check: %s", r.message) to Tokens.Danger
                        }
                        StatePill(text, color, "apikeys_result_openrouter")
                    }
                }
                TvTextField(t("Paste or type the key"), openRouter, { openRouter = it }, tag = "apikeys_openrouter", hint = "OpenRouter", password = true)
                TvTextField(t("Model"), smartModel, { smartModel = it }, tag = "apikeys_smart_model", hint = app.tiviate.data.SMART_MODEL)
                Caption(t("Each search costs a small fraction of a cent on your OpenRouter account. Your typed words and a short list of guide titles and channel names are sent to OpenRouter."))
            }
        }
        RowInset {
            ActionButton(if (checking) ts("Checking…", "api_keys") else t("Save and check"), {
                if (checking) return@ActionButton
                checking = true
                scope.launch {
                    graph.settings.update {
                        it.copy(tmdbKey = tmdb.trim().ifEmpty { null }, omdbKey = omdb.trim().ifEmpty { null }, openSubtitlesKey = openSubtitles.trim().ifEmpty { null })
                    }
                    if (app.tiviate.BuildConfig.SEDATE) {
                        // The default model is not stored: a later default then reaches every TV.
                        graph.settings.update { it.copy(openRouterKey = openRouter.trim().ifEmpty { null }, smartModel = smartModel.trim().takeIf { m -> m.isNotEmpty() && m != app.tiviate.data.SMART_MODEL }) }
                        smartResult = graph.smart.check()
                    }
                    results = services.associateWith { graph.meta.check(it) }
                    checking = false
                }
            }, primary = true, tag = "apikeys_check")
        }
        Caption(t("This product uses the TMDB API but is not endorsed or certified by TMDB."))
    }
}

/** How to get each key, step by step (also in docs/API_KEYS.md). */
@Composable
private fun ApiKeysGuide() {
    val step = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize)
    Column(Modifier.fillMaxWidth().infoPanel(RoundedCornerShape(24.dp)).padding(if (Tokens.minimal) Tokens.RowPadH else 20.dp).testTag("apikeys_guide_text"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 6.dp else 8.dp)) {
        GuideNote(t("Use a phone or a computer for the websites; then type each key here once, or paste it on a phone."), first = true)
        Text("TMDB", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        Text(t("1. Create a free account on themoviedb.org."), style = step)
        Text(t("2. In your account settings, open API and ask for an API key (personal use)."), style = step)
        Text(t("3. Copy the \"API Key\" (the short one, not the long \"Read Access Token\") into TMDB here."), style = step)
        Text("OMDb", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        Text(t("1. Open omdbapi.com/apikey.aspx, choose FREE (1,000 lookups a day) and enter your email."), style = step)
        Text(t("2. Open the link in the email to turn the key on, then copy the key into OMDb here."), style = step)
        Text("OpenSubtitles", style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        Text(t("1. Create a free account on opensubtitles.com."), style = step)
        Text(t("2. Open opensubtitles.com/consumers, add a consumer (any name) and copy its API key into OpenSubtitles here."), style = step)
        Text(t("3. A free key allows a few subtitle downloads a day."), style = step)
        GuideNote(t("To look titles up, Tiviate sends their names to these services. Your playlist, logins and viewing history stay on this device."), first = false)
    }
}

/**
 * The guide's intro and closing note. Minimalist: the same inset as the steps (the guide is already inset; a [Caption]
 * added its own on top) and some room before the closing note. Classic: a [Caption], as before.
 */
@Composable
private fun GuideNote(text: String, first: Boolean) {
    if (!Tokens.minimal) { Caption(text); return }
    Text(text, Modifier.padding(top = if (first) 0.dp else 6.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp))
}

/** Where the grouped panels and the lines between rows go; set while laying out, read while drawing. */
private class PanelGeometry {
    var panels by mutableStateOf(emptyList<Pair<Float, Float>>())
    var lines by mutableStateOf(emptyList<Float>())
}

/**
 * A section's content, scrolling. Rows next to each other (ToggleRow, ValueRow, NavRow: marked [GroupedRow]) share one
 * rounded panel with thin lines between them (design A); headings, help lines and buttons sit between panels.
 * Padding is inside the scroll: the top room keeps the first focused row's ring whole (a scroll clips at its edge),
 * the bottom room lets the last row scroll clear of the screen edge.
 */
@Composable
internal fun SectionColumn(content: @Composable () -> Unit) {
    // Sedate TV: a section shown as part of a category's page adds its rows to that page's column.
    if (LocalInSectionColumn.current) { content(); return }
    val geometry = remember { PanelGeometry() }
    // Minimalist: no panels; the rows stand on the screen with thin outline lines between them, edge to edge.
    val minimal = Tokens.minimal
    val panel = Tokens.Surface
    val line = if (minimal) Tokens.Outline else Tokens.Background
    val top = LocalSectionTop.current
    val scroll = LocalPageScroll.current ?: rememberScrollState() // Sedate TV (round 6): the page's own, from its top
    androidx.compose.runtime.CompositionLocalProvider(
        app.tiviate.ui.components.LocalRowIcon provides ::settingIcon,
        // Minimalist: the rows have no fill of their own until focused, so the list is flat (no tile per row).
        app.tiviate.ui.components.LocalRowContainer provides (if (minimal) Color.Transparent else null),
        LocalInSectionColumn provides true,
    ) { Layout(
        { top?.invoke(); content() },
        Modifier.fillMaxSize()
            // Minimalist: rows cut by the list's edge (under the title, above the help bar) fade out instead of ending mid-letter.
            .then(if (minimal) Modifier.verticalEdgeFade(scroll) else Modifier)
            .verticalScroll(scroll).padding(top = 6.dp, bottom = 48.dp).drawBehind {
            val corner = CornerRadius(24.dp.toPx())
            if (!minimal) geometry.panels.forEach { (top, bottom) -> drawRoundRect(panel, Offset(0f, top), Size(size.width, bottom - top), corner) }
            val inset = if (minimal) 0f else 22.dp.toPx()
            geometry.lines.forEach { y -> drawLine(line, Offset(inset, y), Offset(size.width - inset, y), 1.dp.toPx()) }
        },
    ) { measurables, constraints ->
        val pad = if (minimal) 0 else 6.dp.roundToPx()
        val gap = 6.dp.roundToPx()
        val seam = 1.dp.roundToPx().coerceAtLeast(1)
        val width = constraints.maxWidth
        val grouped = measurables.map { it.layoutId == GroupedRow }
        val placeables = measurables.mapIndexed { i, m ->
            val w = if (grouped[i]) (width - 2 * pad).coerceAtLeast(0) else width
            m.measure(Constraints(minWidth = if (grouped[i]) w else 0, maxWidth = w))
        }
        val ys = IntArray(placeables.size)
        val panels = mutableListOf<Pair<Float, Float>>()
        val lines = mutableListOf<Float>()
        var y = 0
        var top = 0
        placeables.forEachIndexed { i, p ->
            if (grouped[i]) {
                if (i == 0 || !grouped[i - 1]) {
                    if (i > 0) y += gap
                    top = y
                    y += pad
                } else {
                    lines += y + seam / 2f
                    y += seam
                }
                ys[i] = y
                y += p.height
                if (i == placeables.lastIndex || !grouped[i + 1]) {
                    y += pad
                    panels += top.toFloat() to y.toFloat()
                }
            } else {
                if (i > 0) y += gap
                ys[i] = y
                y += p.height
            }
        }
        // At least the screen's height, content at the top: a shorter layout would be centred (blank space above a short section).
        layout(width, maxOf(y, constraints.minHeight)) {
            geometry.panels = panels
            geometry.lines = lines
            placeables.forEachIndexed { i, p -> p.place(if (grouped[i]) pad else 0, ys[i]) }
        }
    } }
}

/**
 * Minimalist: a field, button or other item that is not a row, inset like the rows' text (there is no panel edge to
 * line up with any more). Classic: as before.
 */
@Composable
internal fun RowInset(content: @Composable () -> Unit) {
    if (Tokens.minimal) Box(Modifier.fillMaxWidth().padding(horizontal = Tokens.RowPadH)) { content() } else content()
}

/** [RowInset] for a Row or Column that holds fields or buttons. */
internal fun Modifier.rowInset(): Modifier = if (Tokens.minimal) padding(horizontal = Tokens.RowPadH) else this

@Composable
internal fun Caption(text: String) = Text(text, Modifier.padding(horizontal = Tokens.RowPadH), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp))

/**
 * Help that follows a row (or a few) and belongs to it. Minimalist: right under the row (2 dp, not the list's 6 dp gap)
 * and a little more room after it, so it doesn't float between two rows now that there is no panel. Classic: a [Caption].
 */
@Composable
private fun Footnote(text: String) {
    if (!Tokens.minimal) { Caption(text); return }
    Text(
        text,
        Modifier.padding(horizontal = Tokens.RowPadH).layout { m, c ->
            val p = m.measure(c)
            val up = 4.dp.roundToPx()
            val after = 6.dp.roundToPx()
            layout(p.width, (p.height - up + after).coerceAtLeast(0)) { p.place(0, -up) }
        },
        style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp),
    )
}

/** A setting showing its current value in a pill; OK moves to the next choice. Its help line, if any, sits under the name. */
@Composable
internal fun ValueRow(label: String, value: String, tag: String, caption: String? = null, swatch: androidx.compose.ui.graphics.Color? = null, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val badge = if (Tokens.RowIcons) app.tiviate.ui.components.LocalRowIcon.current(tag) else null
    // Minimalist: the value is plain accent text, no pill.
    val minimal = Tokens.minimal
    // Minimalist: the value turns to the text colour while the row is focused (accent on the accent-tinted fill read poorly).
    var focused by remember { mutableStateOf(false) }
    // On a touch screen a tapped row keeps the focus without any fill: its value stays in the accent colour there.
    val touched = minimal && LocalFormFactor.current != FormFactor.TV &&
        androidx.compose.ui.platform.LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Touch
    FocusSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = rowMinHeight()).layoutId(GroupedRow).settingHelp(caption).testTag(tag)
            .then(if (minimal) Modifier.onFocusChanged { focused = it.hasFocus } else Modifier),
        shape = Tokens.RowShape,
        container = app.tiviate.ui.components.LocalRowContainer.current ?: Tokens.Surface,
        scale = 1.01f,
    ) {
        Row(rowCentre().fillMaxWidth().padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            badge?.let { app.tiviate.ui.components.RowIcon(it) }
            SideOrUnder(Modifier.weight(1f), { app.tiviate.ui.components.RowText(label, caption) }) {
                Row(
                    if (minimal) Modifier.widthIn(max = 280.dp)
                    else Modifier.widthIn(max = 280.dp).background(Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface), Tokens.PillShape).padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    swatch?.let { Box(Modifier.size(if (minimal) 12.dp else 14.dp).background(it, CircleShape)) }
                    Text(value, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (minimal && focused && !touched) Tokens.Text else Tokens.Cyan, fontSize = 14.sp, fontWeight = if (minimal) FontWeight.Medium else FontWeight.Bold))
                }
            }
        }
    }
}

/**
 * A setting's name and what sits on its right (a value, buttons): side by side while the name keeps [minText] of room,
 * else the right-hand part goes under the name. On a phone a long value ("Up: next channel · Down: options") squeezed
 * the name into a column one word wide.
 */
@Composable
private fun SideOrUnder(modifier: Modifier, text: @Composable () -> Unit, minText: androidx.compose.ui.unit.Dp = 150.dp, side: @Composable () -> Unit) {
    Layout(contents = listOf(text, side), modifier = modifier) { (textPart, sidePart), c ->
        val gap = 14.dp.roundToPx()
        val under = 8.dp.roundToPx()
        val v = sidePart.first().measure(Constraints(maxWidth = c.maxWidth))
        if (c.maxWidth - v.width - gap >= minText.roundToPx()) {
            val t = textPart.first().measure(Constraints(maxWidth = c.maxWidth - v.width - gap))
            val h = maxOf(t.height, v.height)
            layout(c.maxWidth, h) { t.place(0, (h - t.height) / 2); v.place(c.maxWidth - v.width, (h - v.height) / 2) }
        } else {
            val t = textPart.first().measure(Constraints(maxWidth = c.maxWidth))
            layout(c.maxWidth, t.height + under + v.height) { t.place(0, 0); v.place(0, t.height + under) }
        }
    }
}

/**
 * An action or another screen as a row with a ›, in the same panel as the settings around it: Down reaches it like
 * any setting, instead of a small button found with Left/Right.
 */
@Composable
internal fun NavRow(
    label: String, onClick: () -> Unit, tag: String? = null, caption: String? = null, danger: Boolean = false, icon: ImageVector? = null,
    /** The caption is information (a state, a result), not help: always under the name, never in the help bar. */
    inlineCaption: Boolean = false,
    /** Where the focus is sent back to this row (a FocusRequester); Classic and Minimalist look the same either way. */
    modifier: Modifier = Modifier,
    /** A row that opens and closes something under it: Minimalist shows ⌄ / ⌃ (as [Folded] does) instead of ›. */
    expanded: Boolean? = null,
    /** Sedate TV (round 6): signs out, deletes, clears or resets: never where the focus lands by itself ([destructiveRow]). */
    destructive: Boolean = danger,
) {
    FocusSurface(
        onClick = onClick,
        modifier = modifier.then(if (destructive) Modifier.destructiveRow() else Modifier).fillMaxWidth().heightIn(min = rowMinHeight()).layoutId(GroupedRow).settingHelp(if (inlineCaption) null else caption).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        shape = Tokens.RowShape,
        container = app.tiviate.ui.components.LocalRowContainer.current ?: Tokens.Surface,
        scale = 1.01f,
    ) {
        Row(rowCentre().fillMaxWidth().padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (Tokens.RowIcons) (icon ?: app.tiviate.ui.components.LocalRowIcon.current(tag))?.let { app.tiviate.ui.components.RowIcon(it, danger) }
            app.tiviate.ui.components.RowText(label, caption, Modifier.weight(1f), color = if (danger) Tokens.Danger else Tokens.Text, inlineCaption = inlineCaption)
            Icon(
                when {
                    expanded == null || !Tokens.minimal -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    expanded -> Icons.Rounded.ExpandLess
                    else -> Icons.Rounded.ExpandMore
                },
                contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** A value changed with − and + (a guide's time offset): the name, then two small buttons, inside a settings panel. */
@Composable
private fun StepperRow(label: String, labelTag: String, minus: String, minusTag: String, onMinus: () -> Unit, plus: String, plusTag: String, onPlus: () -> Unit) {
    Row(
        // One focus group as wide as the row: Up/Down from the rows around it land on its buttons. Alone, the small
        // buttons on the right lost to the full-width rows above and below, and the D-pad could never reach them.
        Modifier.fillMaxWidth().heightIn(min = rowMinHeight()).layoutId(GroupedRow).focusGroup().padding(horizontal = Tokens.RowPadH, vertical = if (Tokens.minimal) 4.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SideOrUnder(Modifier.weight(1f), { Text(label, Modifier.testTag(labelTag), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = if (Tokens.minimal) FontWeight.Normal else FontWeight.Medium)) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StepButton(minus, onMinus, minusTag)
                StepButton(plus, onPlus, plusTag)
            }
        }
    }
}

/** One of [StepperRow]'s buttons. Minimalist: outlined, no fill (48 dp tall on a touch screen). Classic: an [ActionButton]. */
@Composable
private fun StepButton(text: String, onClick: () -> Unit, tag: String) {
    if (!Tokens.minimal) { ActionButton(text, onClick, tag = tag); return }
    // The outline turns to the accent with the focus ring (which a touch screen doesn't show).
    var focused by remember { mutableStateOf(false) }
    val ring = focused && androidx.compose.ui.platform.LocalInputModeManager.current.inputMode != androidx.compose.ui.input.InputMode.Touch
    FocusSurface(
        onClick = onClick,
        modifier = Modifier.minimalTouchTarget().onFocusChanged { focused = it.isFocused }
            .border(1.dp, if (ring) Tokens.Cyan else Tokens.Outline, Tokens.PillShape).testTag(tag),
        shape = Tokens.PillShape,
        container = Color.Transparent,
    ) {
        Text(text, Modifier.align(Alignment.Center).padding(horizontal = 20.dp, vertical = 7.dp), maxLines = 1, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
    }
}

/** A line of information inside a settings panel (a code, a state, an error): no ›, nothing to press. */
@Composable
internal fun InfoRow(label: String, caption: String? = null, color: androidx.compose.ui.graphics.Color = Tokens.Text, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.RowMinHeight).layoutId(GroupedRow).padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Nothing here takes the focus, so the help line stays under the name (also with the Minimalist help bar).
        InlineRowText(label, caption, Modifier.weight(1f), color = color)
        trailing?.invoke()
    }
}

/** A short coloured state in a pill (Key works, Key not accepted…). */
@Composable
private fun StatePill(text: String, color: androidx.compose.ui.graphics.Color, tag: String) {
    Text(
        text,
        // Minimalist: plain coloured text, no pill.
        (if (Tokens.minimal) Modifier else Modifier.background(color.copy(alpha = 0.16f).compositeOver(Tokens.Surface), Tokens.PillShape).padding(horizontal = 12.dp, vertical = 5.dp)).testTag(tag),
        style = TextStyle(color = color, fontSize = 13.sp, fontWeight = if (Tokens.minimal) FontWeight.SemiBold else FontWeight.Bold),
    )
}

private fun <T> List<T>.after(current: T): T = this[(indexOf(current).coerceAtLeast(0) + 1) % size]

@Composable
internal fun GeneralSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var ua by remember(settings.defaultUserAgent) { mutableStateOf(settings.defaultUserAgent.orEmpty()) }
    var pickLanguage by remember { mutableStateOf(false) }
    val languageRow = remember { FocusRequester() }
    var backToLanguage by remember { mutableStateOf(false) }
    LaunchedEffect(backToLanguage) { if (backToLanguage) { refocusRow(languageRow); backToLanguage = false } }
    fun update(transform: (AppSettings) -> AppSettings) = scope.launch { graph.settings.update(transform) }
    if (pickLanguage) {
        SettingsOverlay {
        app.tiviate.ui.player.ChoiceDialog(
            title = t("Language"),
            choices = listOf(app.tiviate.ui.player.Choice(t("TV's language"), settings.language == null) { pickLanguage = false; update { it.copy(language = null) } }) +
                app.tiviate.ui.I18n.LANGUAGES.map { (tag, name) ->
                    app.tiviate.ui.player.Choice(name, settings.language == tag) { pickLanguage = false; update { it.copy(language = tag) } }
                },
            tag = "language_dialog",
            onDismiss = { pickLanguage = false; backToLanguage = true },
        )
        // Back closes the list only (it also left Settings), and the focus goes back to the Language row.
        androidx.activity.compose.BackHandler { pickLanguage = false; backToLanguage = true }
        }
        return
    }
    SectionColumn {
        Part("g_lang") {
        ValueRow(t("Language"), settings.language?.let { tag -> app.tiviate.ui.I18n.LANGUAGES.firstOrNull { it.first == tag }?.second } ?: t("TV's language"), "setting_language", modifier = Modifier.focusRequester(languageRow)) { pickLanguage = true }
        }
        Part("g_start_h") {
        Heading(ts("When Tiviate starts", "heading"))
        }
        Part("g_start") {
        ToggleRow(t("Open last channel fullscreen on start"), settings.startFullscreen, { update { it.copy(startFullscreen = !it.startFullscreen) } }, tag = "setting_start_fullscreen", caption = t("When off, Tiviate starts on the TV guide; OK on a channel plays it."))
        // Phones upright (GitHub discussion #42): the last channel plays below the list; a TV always resumes it.
        if (LocalFormFactor.current != FormFactor.TV) {
            ToggleRow(t("Play the last channel when Tiviate opens"), settings.resumeOnPhone, { update { it.copy(resumeOnPhone = !it.resumeOnPhone) } }, tag = "setting_resume_phone")
        }
        ToggleRow(
            t("Show the TV guide"), settings.guideScreen, { update { it.copy(guideScreen = !it.guideScreen) } }, tag = "setting_guide_screen",
            caption = t("When off, Tiviate opens fullscreen, Right opens the channel list and Back leaves the app.") +
                (if (!settings.guideScreen) " " + t("The TV guide is still in the player's options when your playlist has one.") else ""),
        )
        val context = androidx.compose.ui.platform.LocalContext.current
        // Google Play builds leave out starting with the TV: it needs "Display over other apps", which Play restricts.
        if (!BuildConfig.PLAY) {
            ToggleRow(t("Start Tiviate when the TV turns on"), settings.autoStartOnBoot, {
                val turningOn = !settings.autoStartOnBoot
                update { it.copy(autoStartOnBoot = turningOn) }
                if (turningOn) AutoStart.askPermissionIfNeeded(context)
            }, tag = "setting_autostart", caption = t("On Android 10 and newer, allow \"Display over other apps\" for Tiviate when asked — the TV needs it to open Tiviate at start-up."))
        }
        }
        Part("g_back") {
        SectionOnlyHeading(t("Back"))
        // GitHub #63 (trmdi): Back from the guide back to the channel, not out of Tiviate.
        ToggleRow(t("Back in the TV guide returns to the channel"), settings.guideBackToVideo, { update { it.copy(guideBackToVideo = !it.guideBackToVideo) } }, tag = "setting_guide_back_to_video", caption = t("Back then goes between the channel and the TV guide; leave Tiviate with Exit Tiviate in the options."))
        ToggleRow(t("Confirm exit with a second Back"), settings.confirmExit, { update { it.copy(confirmExit = !it.confirmExit) } }, tag = "setting_confirm_exit")
        }
        // Sedate TV: the help says what the switch does (the PIN hint belonged to Parental control).
        Part("g_play_in_settings") {
        ToggleRow(t("Keep the channel playing in Settings"), settings.playInSettings, { update { it.copy(playInSettings = !it.playInSettings) } }, tag = "setting_play_in_settings", caption = if (BuildConfig.SEDATE) t(SedateCopy.KEEP_WATCHING_HELP) else t("To lock Settings with a PIN: Parental control → Lock Settings too."))
        }
        Part("g_conn") {
        Heading(t("Connection"))
        RowInset { TvTextField(t("Default User-Agent (optional)"), ua, { ua = it }, tag = "setting_ua", hint = t("Leave empty to use Tiviate's")) }
        RowInset { ActionButton(t("Save User-Agent"), { update { it.copy(defaultUserAgent = ua.trim().ifEmpty { null }) } }) }
        var udpProxy by remember(settings.udpProxy) { mutableStateOf(settings.udpProxy.orEmpty()) }
        RowInset { TvTextField(t("UDP proxy (optional)"), udpProxy, { udpProxy = it }, tag = "setting_udp_proxy", hint = "192.168.1.1:4022") }
        Caption(t("For udp:// and rtp:// multicast channels: the address of a udpxy proxy on your network."))
        RowInset { ActionButton(t("Save proxy"), { update { it.copy(udpProxy = udpProxy.trim().ifEmpty { null }) } }, tag = "setting_udp_proxy_save") }
        }
    }
}

@Composable
internal fun RemoteSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    SectionColumn {
        Part("r_nav") {
        ValueRow(
            t("Up / Down while watching"),
            if (settings.upDownMode == UpDownMode.UP_NEXT_DOWN_OPTIONS) t("Up: next channel · Down: options") else t("Up and Down: change channel"),
            "setting_updown",
            caption = t("Menu or a long press of OK always opens the options. CH+ and CH− always change channel."),
        ) {
            scope.launch {
                graph.settings.update {
                    it.copy(upDownMode = if (it.upDownMode == UpDownMode.ZAP) UpDownMode.UP_NEXT_DOWN_OPTIONS else UpDownMode.ZAP)
                }
            }
        }
        ToggleRow(t("Swap channel up and down"), settings.invertChannelKeys, {
            scope.launch { graph.settings.update { it.copy(invertChannelKeys = !it.invertChannelKeys) } }
        }, tag = "setting_invert_channel_keys", caption = t("Up and CH+ go to the previous channel, Down and CH− to the next."))
        ToggleRow(t("Left / Right change channel"), settings.leftRightZap, {
            scope.launch { graph.settings.update { it.copy(leftRightZap = !it.leftRightZap) } }
        }, tag = "setting_left_right_zap", caption = t("When on, the channel list and groups are on OK → Channels."))
        ToggleRow(t("OK opens the channel list"), settings.okOpensChannelList, {
            scope.launch { graph.settings.update { it.copy(okOpensChannelList = !it.okOpensChannelList, okShowsInfo = false) } }
        }, tag = "setting_ok_list")
        // A viewer's email: OK shows what's on, and it goes away by itself.
        ToggleRow(t("OK shows the info bar"), settings.okShowsInfo, {
            scope.launch { graph.settings.update { it.copy(okShowsInfo = !it.okShowsInfo, okOpensChannelList = false) } }
        }, tag = "setting_ok_info", caption = t("Hold OK or press Menu for the player options."))
        ToggleRow(t("Loop lists"), settings.wrapLists, {
            scope.launch { graph.settings.update { it.copy(wrapLists = !it.wrapLists) } }
        }, tag = "setting_wrap_lists", caption = t("Down on the last channel or TV guide row goes back to the first. The channel list and the option cards also go round the other way."))
        ToggleRow(t("Media buttons change channel"), settings.mediaButtons, {
            scope.launch { graph.settings.update { it.copy(mediaButtons = !it.mediaButtons) } }
        }, tag = "setting_media_buttons", caption = t("Next and Previous on headphones, Bluetooth remotes and car steering wheels switch channels, and Play/Pause pauses."))
        ToggleRow(t("Left goes back to aired programmes"), settings.leftToArchive, {
            scope.launch { graph.settings.update { it.copy(leftToArchive = !it.leftToArchive) } }
        }, tag = "setting_left_archive", caption = t("Channels with an archive, in the TV guide and the channel list: Left goes to the programmes you can watch again. Hold Left for the groups."))
        }
        val nav = LocalNavigator.current
        Part("r_cards") {
        NavRow(t("Option cards (show, hide, order)"), { SettingsMemory.openedFrom = "option_cards"; nav.push(Screen.OptionCards) }, tag = "setting_option_cards", modifier = pageRow("option_cards"))
        }
        Part("r_buttons") {
        NavRow(ts("Remote buttons", "settings_row"), { SettingsMemory.openedFrom = "remote_buttons"; nav.push(Screen.RemoteButtonSettings) }, tag = "setting_remote_buttons", modifier = pageRow("remote_buttons"))
        }
    }
}

/** "0 h", "+1 h", "−2 h 30 min". */
internal fun offsetLabel(minutes: Int): String {
    if (minutes == 0) return "0 h"
    val sign = if (minutes > 0) "+" else "−"
    val m = kotlin.math.abs(minutes)
    return sign + (m / 60).toString() + " h" + if (m % 60 != 0) " ${m % 60} min" else ""
}

@Composable
internal fun RecordingSection() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    SectionColumn {
        Part("rec_top") {
        Caption(t("Record the channel you are watching from the options, or a programme from the TV guide (long-press OK on it). While it records, a recording uses one of your provider's connections."))
        ToggleRow(t("Allow recording"), settings.recordingAllowed, { scope.launch { graph.settings.update { it.copy(recordingAllowed = !it.recordingAllowed) } } }, tag = "setting_recording_allowed", caption = t("Off: Record disappears from the player options and the TV guide, so nobody fills the storage by mistake. Recordings already made or booked stay."))
        }
        // Sedate TV: Google Drive as the place for recordings. Sedate TV (ui-fix): "Save recordings to" lives there now, one
        // row for this device, a USB drive or Google Drive (it was two rows that said the same thing).
        Part("rec_storage") {
        RecordingDriveSection()
        }
        Part("rec_timing") {
        ValueRow(t("Start recordings early"), tf("%d min", settings.recordEarlyMin), "setting_record_early") {
            scope.launch { graph.settings.update { it.copy(recordEarlyMin = listOf(0, 1, 2, 5, 10, 15).after(it.recordEarlyMin)) } }
        }
        ValueRow(t("End recordings late"), tf("%d min", settings.recordLateMin), "setting_record_late") {
            scope.launch { graph.settings.update { it.copy(recordLateMin = listOf(0, 2, 5, 10, 15, 30, 45, 60, 90).after(it.recordLateMin)) } }
        }
        Footnote(t("Guides are often a few minutes off: a programme recorded from the TV guide starts this much earlier and ends this much later."))
        }
        Part("rec_dl") {
        ToggleRow(t("Download films and episodes"), settings.downloads, { scope.launch { graph.settings.update { it.copy(downloads = !it.downloads) } } }, tag = "setting_downloads", caption = t("A Download button on films, and hold OK on an episode. Downloads are kept, played and deleted with the recordings; while one downloads it uses one of your provider's connections."))
        NavRow(t("Open recordings"), { nav.push(Screen.Recordings) }, tag = "setting_open_recordings")
        }
        Part("rec_autodel") {
        AutoDeleteRows() // Sedate TV: automatic deletion (AutoDeleteSettings.kt)
        }
    }
}

private enum class PinStep { NEW, CONFIRM, CHECK_THEN_NEW, CHECK_THEN_OFF }

@Composable
internal fun ParentalSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var step by remember { mutableStateOf<PinStep?>(null) }
    var firstPin by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var settingWord by remember { mutableStateOf(false) }
    // The row that opened the PIN pad (Set, Change, Turn off): the focus goes back to it when the pad closes
    // (it fell to the section list). Gone (a PIN just set or removed): the focus stays where it fell.
    val pinSetRow = remember { FocusRequester() }
    val pinChangeRow = remember { FocusRequester() }
    val pinOffRow = remember { FocusRequester() }
    var pinFrom by remember { mutableStateOf<FocusRequester?>(null) }
    var backToPinRow by remember { mutableStateOf(false) }
    LaunchedEffect(backToPinRow) { if (backToPinRow) { pinFrom?.let { refocusRow(it) }; backToPinRow = false } }
    fun closePin() { step = null; backToPinRow = true }
    if (settingWord) {
        SettingsOverlay {
        app.tiviate.ui.organise.TextInputDialog(t("Recovery word"), t("A word only grown-ups know (empty: none)"), "", onSave = { word ->
            settingWord = false
            scope.launch { graph.settings.update { it.copy(pinRecoveryHash = word.takeIf(String::isNotBlank)?.let(Parental::recoveryHash)) } }
            note = if (word.isBlank()) t("Recovery word removed") else t("Recovery word saved")
        }, onCancel = { settingWord = false }, tag = "pin_recovery_dialog")
        }
        return
    }
    SectionColumn {
        Caption(t("A 4-digit PIN locks the channels and groups you choose. Long-press OK on a channel (or in a group) and pick Lock. Locked channels ask for the PIN before they play."))
        // Sedate TV leaves this line out: the switch it names is a few rows below.
        if (!BuildConfig.SEDATE) Caption(t("The same PIN can lock Settings too, so nobody changes them without it (Lock Settings too, once a PIN is set)."))
        if (settings.pinHash == null) {
            NavRow(t("Set a PIN"), { note = null; pinFrom = pinSetRow; step = PinStep.NEW }, tag = "setting_pin_set", modifier = Modifier.focusRequester(pinSetRow))
        } else {
            Caption(tf("Locked: %1\$d channels, %2\$d groups", settings.lockedChannels.size, settings.lockedGroups.size))
            ToggleRow(t("Lock Settings too"), settings.lockSettings, {
                scope.launch { graph.settings.update { it.copy(lockSettings = !it.lockSettings) } }
            }, tag = "setting_lock_settings")
            ValueRow(
                t("Stay unlocked"),
                when (settings.unlockMinutes) {
                    0 -> t("Until you leave Tiviate")
                    app.tiviate.data.UNLOCK_EVERY_TIME -> t("Ask every time")
                    else -> tf("%d min", settings.unlockMinutes)
                },
                "setting_unlock_minutes",
            ) {
                scope.launch { graph.settings.update { it.copy(unlockMinutes = listOf(0, app.tiviate.data.UNLOCK_EVERY_TIME, 10, 30, 60, 120).after(it.unlockMinutes)) } }
            }
            ValueRow(
                t("Close the PIN screen after"),
                when (val sec = settings.pinTimeoutSec) { 0 -> t("Off"); in 1..59 -> tf("%d s", sec); else -> tf("%d min", sec / 60) },
                "setting_pin_timeout",
            ) {
                scope.launch { graph.settings.update { it.copy(pinTimeoutSec = listOf(0, 30, 60, 120).after(it.pinTimeoutSec)) } }
            }
            ToggleRow(t("Pause the PIN after 5 wrong tries"), settings.pinLockout, { scope.launch { graph.settings.update { it.copy(pinLockout = !it.pinLockout) } } }, tag = "setting_pin_lockout")
            NavRow(t("Change PIN"), { note = null; pinFrom = pinChangeRow; step = PinStep.CHECK_THEN_NEW }, tag = "setting_pin_change", modifier = Modifier.focusRequester(pinChangeRow))
            ValueRow(t("Recovery word"), if (settings.pinRecoveryHash != null) t("Set") else t("None"), "setting_pin_recovery", caption = t("If the PIN is forgotten, the PIN pad's Forgot PIN? takes this word instead: it opens the lock and removes the PIN, to choose a new one.")) { settingWord = true }
            NavRow(t("Turn off parental control"), { note = null; pinFrom = pinOffRow; step = PinStep.CHECK_THEN_OFF }, tag = "setting_pin_off", danger = true, modifier = Modifier.focusRequester(pinOffRow))
        }
        note?.let { Caption(it) }
    }
    SettingsOverlay {
    when (step) {
        PinStep.NEW -> PinDialog(t("Choose a 4-digit PIN"), onPin = { pin -> firstPin = pin; step = PinStep.CONFIRM; true }, onCancel = { closePin() })
        PinStep.CONFIRM -> PinDialog(t("Enter the same PIN again"), onPin = { pin ->
            if (pin == firstPin) {
                scope.launch { graph.settings.update { it.copy(pinHash = Parental.hash(pin)) } }
                graph.player.unlock()
                note = t("PIN saved")
            } else {
                note = t("The PINs didn't match. Try again.")
            }
            closePin()
            true
        }, onCancel = { closePin() })
        PinStep.CHECK_THEN_NEW, PinStep.CHECK_THEN_OFF -> PinDialog(t("Enter the current PIN"), onPin = { pin ->
            Parental.matches(settings, pin).also { ok ->
                if (!ok) return@also
                if (step == PinStep.CHECK_THEN_NEW) {
                    step = PinStep.NEW
                } else {
                    scope.launch { graph.settings.update { it.copy(pinHash = null, pinRecoveryHash = null, lockedChannels = emptySet(), lockedGroups = emptySet(), lockSettings = false) } }
                    note = t("Parental control is off")
                    closePin()
                }
            }
        }, onCancel = { closePin() })
        null -> Unit
    }
    }
}

@Composable
internal fun Heading(text: String) =
    // Minimalist: a small secondary label over its rows, in line with their names.
    if (Tokens.minimal) Text(text, Modifier.padding(start = Tokens.RowPadH, top = 10.dp), style = TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
    else Text(text, Modifier.padding(start = 4.dp, top = 14.dp, bottom = 2.dp), style = TextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))

@Composable
internal fun PlaylistsSection() {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val playlists by graph.playlists.playlists.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var confirm by remember { mutableStateOf<PlaylistEntity?>(null) }
    // Where the focus goes back to after the confirm box closes without deleting: that playlist's Delete row (the
    // rows were built again and the focus fell to the sections).
    var backToDelete by remember { mutableStateOf<Long?>(null) }
    val deleteRow = remember { FocusRequester() }

    val pending = confirm
    if (pending != null) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { focusSoon(first) }
        // Back closes the box (it left Settings).
        androidx.activity.compose.BackHandler { backToDelete = pending.id; confirm = null }
        val minimal = Tokens.minimal
        Column(Modifier.fillMaxWidth().background(Tokens.Surface, Tokens.Shape).padding(if (minimal) 16.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(if (minimal) Tokens.Gap else 12.dp)) {
            Text(tf("Delete “%s”?", pending.name), style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold))
            // Minimalist: the text starts where the title does ([Caption] adds the rows' inset).
            if (minimal) Text(t("Its channels, favorites and history on this device are removed."), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp))
            else Caption(t("Its channels, favorites and history on this device are removed."))
            Row(horizontalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
                ActionButton(t("Delete"), {
                    confirm = null
                    // On the app's scope: leaving Settings right away must not stop a delete halfway.
                    graph.appScope.launch {
                        graph.player.stop()
                        graph.playlists.delete(pending.id)
                        val remaining = graph.db.playlists().all()
                        if (remaining.isEmpty()) {
                            graph.settings.update { it.copy(activePlaylistId = null, lastChannelKey = null, lastGroup = null) }
                            nav.replaceAll(Screen.Welcome)
                        } else if (settings.activePlaylistId == pending.id) {
                            graph.settings.update { it.copy(activePlaylistId = (remaining.firstOrNull { p -> p.enabled } ?: remaining.first()).id, lastChannelKey = null, lastGroup = null) }
                        }
                    }
                    // Minimalist: a red word on the button, a red-tinted fill when focused (Classic: the filled accent button).
                }, primary = !minimal, danger = minimal, tag = "confirm_delete")
                // Sedate TV (round 6): the focus starts on the safe choice.
                ActionButton(t("Cancel"), { backToDelete = pending.id; confirm = null }, Modifier.focusRequester(first))
            }
        }
        return
    }

    LaunchedEffect(backToDelete) { if (backToDelete != null) { focusSoon(deleteRow); backToDelete = null } }
    SectionColumn {
        Part("p_manage") {
        // Your playlists first: most come here to manage them; the options follow, grouped.
        // The same player model the Live screen uses: switching here plays the new playlist there.
        val player: app.tiviate.ui.player.PlayerViewModel = androidx.lifecycle.viewmodel.compose.viewModel(factory = app.tiviate.ui.player.PlayerViewModel.factory(graph))
        playlists.forEachIndexed { i, p ->
            // Keyed: after Move up / down the focused button travels with its playlist.
            androidx.compose.runtime.key(p.id) {
                PlaylistCard(
                    i, p, active = p.id == settings.activePlaylistId, movable = playlists.size > 1, onDelete = { confirm = p }, onUse = { player.switchPlaylist(p.id); nav.replaceAll(Screen.Player) },
                    deleteFocus = deleteRow.takeIf { backToDelete == p.id },
                )
            }
        }
        if (playlists.any { !it.enabled }) Caption(t("A playlist that is off keeps its channels but is not updated, not offered when switching and not used as a backup."))
        if (playlists.size > 1) {
            var updatingAll by remember { mutableStateOf(false) }
            NavRow(if (updatingAll) t("Updating…") else t("Update all playlists"), {
                if (!updatingAll) {
                    updatingAll = true
                    graph.appScope.launch { graph.playlists.syncAll(); updatingAll = false }
                }
            }, tag = "playlist_update_all")
        }
        // Rows, not a line of buttons: Down walks through them like the settings (design A); same words as the welcome screen.
        Heading(t("Add another playlist"))
        NavRow(t("M3U link"), { SettingsMemory.openedFrom = "add_m3u"; nav.push(Screen.AddPlaylist(PlaylistType.M3U_URL)) }, caption = t("Paste a playlist web address"), icon = Icons.Rounded.Link, modifier = pageRow("add_m3u"))
        NavRow(t("Xtream Codes"), { SettingsMemory.openedFrom = "add_xtream"; nav.push(Screen.AddPlaylist(PlaylistType.XTREAM)) }, caption = t("Server, username and password"), icon = Icons.Rounded.Key, modifier = pageRow("add_xtream"))
        NavRow(t("Stalker portal"), { SettingsMemory.openedFrom = "add_stalker"; nav.push(Screen.AddPlaylist(PlaylistType.STALKER)) }, tag = "add_stalker", caption = t("Portal address and MAC"), modifier = pageRow("add_stalker"))
        NavRow(t("Local file"), { SettingsMemory.openedFrom = "add_file"; nav.push(Screen.AddPlaylist(PlaylistType.M3U_FILE)) }, caption = t("An .m3u file on this device"), icon = Icons.Rounded.FolderOpen, modifier = pageRow("add_file"))
        // Organise from your phone (0.7.4): the page is served only while this panel is open.
        val active = settings.activePlaylistId
        if (active != null) {
            var organising by remember { mutableStateOf(false) }
            NavRow(
                if (organising) t("Stop organising from your phone") else t("Organise from your phone"), { organising = !organising }, tag = "setting_organise_phone",
                caption = t("Hide, rename and move groups and channels from a phone on the same Wi-Fi, or copy this TV's setup to another TV."),
            )
            if (organising) {
                val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
                val organiser = remember(active) {
                    app.tiviate.data.PhoneOrganiser(
                        graph.channels, active,
                        backup = { app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME).toJson() },
                        restore = { json ->
                            require(org.json.JSONObject(json).optString("app") in app.tiviate.APP_NAMES) { "Not a ${app.tiviate.APP_NAME} backup" }
                            graph.appScope.launch {
                                restoreJson(graph, json)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { activity?.recreate() }
                            }
                        },
                        addGuide = { url -> graph.playlists.addEpgSource(url) },
                    )
                }
                // On a TV the panel opened below the screen, and Down had nothing to move to (Reddit, Tokyotree, 5 Dec 2026):
                // it scrolls into view, again as it grows (the code shows once its server is up).
                val inView = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
                // Only its top part, at most half the screen (the code and QR code are there): asked for the whole panel once
                // it was taller than the list's visible area (with the help line, on a 1080p TV), the scrolling never
                // finished and the list kept moving a few pixels up and down for as long as the panel was open.
                val half = with(androidx.compose.ui.platform.LocalDensity.current) { androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp.toPx() } / 2
                var panelSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
                LaunchedEffect(panelSize) {
                    // Minimalist: at most once, briefly, so the list always comes to rest.
                    if (panelSize.height > 0) kotlinx.coroutines.withTimeoutOrNull(600) { inView.bringIntoView(androidx.compose.ui.geometry.Rect(0f, 0f, panelSize.width.toFloat(), minOf(panelSize.height.toFloat(), half))) }
                }
                app.tiviate.ui.components.PhonePanel(
                    app.tiviate.data.PhoneLink.Form.ORGANISE, onReceive = {},
                    Modifier.fillMaxWidth().bringIntoViewRequester(inView).onSizeChanged { panelSize = it },
                    onAsk = organiser::answer,
                )
            }
        }
        }
        Part("p_channels") {
        SectionOnlyHeading(t("Channels"))
        ToggleRow(t("Tidier channel names"), settings.plainChannelNames, {
            val on = !settings.plainChannelNames
            scope.launch { graph.settings.update { it.copy(plainChannelNames = on) }; graph.playlists.applyPlainNames(on) }
        }, tag = "setting_plain_names", caption = t("Styled letters such as ⓋⒾⓅ or ᴿᴬᵂ become plain, symbols go, and rows like \"##### UK SPORTS #####\" that only separate the list are hidden."))
        ValueRow(t("Sort channels"), settings.channelSort.label, "setting_channel_sort") {
            scope.launch { graph.settings.update { it.copy(channelSort = ChannelSort.entries.after(it.channelSort)) } }
        }
        ToggleRow(t("Number every group 1, 2, 3…"), settings.numberEachGroup, { scope.launch { graph.settings.update { it.copy(numberEachGroup = !it.numberEachGroup) } } }, tag = "setting_number_each_group", caption = t("Each group counts its channels from 1, and the number keys pick from the group you are in. All channels keeps the playlist's numbers."))
        ToggleRow(t("Give a channel's repeats one number"), settings.oneNumberForRepeats, { scope.launch { graph.settings.update { it.copy(oneNumberForRepeats = !it.oneNumberForRepeats) } } }, tag = "setting_one_number_repeats")
        }
        Part("p_open_on") {
        ValueRow(t("Open a playlist on"), settings.openPlaylistOn.label, "setting_open_on") {
            scope.launch { graph.settings.update { it.copy(openPlaylistOn = OpenOn.entries.after(it.openPlaylistOn)) } }
        }
        }
        Part("p_guide_h") {
        Heading(t("Guide"))
        }
        Part("p_guide") {
        ToggleRow(t("Match guides more loosely"), settings.looseGuideMatch, {
            val on = !settings.looseGuideMatch
            scope.launch { graph.settings.update { it.copy(looseGuideMatch = on) }; graph.playlists.relinkGuides(on, settings.guideIdOnly) }
        }, tag = "setting_loose_guide", caption = t("More channels find their guide: \"&\" counts as \"and\", long names one letter apart match, and a channel without a guide takes its other copy's. Hold OK on a channel → Assign guide to fix one."))
        ToggleRow(t("Match guides by channel id only"), settings.guideIdOnly, {
            val on = !settings.guideIdOnly
            scope.launch { graph.settings.update { it.copy(guideIdOnly = on) }; graph.playlists.relinkGuides(settings.looseGuideMatch, on) }
        }, tag = "setting_guide_id_only", caption = t("For a guide made for your list: a channel gets a guide only when its tvg-id is the guide's channel id, never by its name."))
        }
        Part("p_fav") {
        // Favorites (Reddit, r/Tiviate): their own sort, and numbers 1, 2, 3… for the remote's number keys.
        Heading(t("Favorites"))
        ValueRow(t("Sort favorites"), settings.favoritesSort.label, "setting_favorites_sort") {
            scope.launch { graph.settings.update { it.copy(favoritesSort = listOf(ChannelSort.MANUAL, ChannelSort.NAME, ChannelSort.NUMBER).after(it.favoritesSort)) } }
        }
        ToggleRow(t("Number favorites 1, 2, 3…"), settings.numberFavorites, { scope.launch { graph.settings.update { it.copy(numberFavorites = !it.numberFavorites) } } }, tag = "setting_number_favorites", caption = t("In Favorites the list counts from 1, and the number keys pick from it."))
        }
        Part("p_updates") {
        SectionOnlyHeading(t("Updates"))
        ValueRow(t("Update playlists"), settings.playlistUpdate.label, "setting_playlist_update") {
            scope.launch { graph.settings.update { it.copy(playlistUpdate = app.tiviate.data.PlaylistUpdate.entries.after(it.playlistUpdate)) } }
        }
        ToggleRow(t("Don't load hidden groups"), settings.skipHiddenGroups, {
            scope.launch {
                graph.settings.update { it.copy(skipHiddenGroups = !it.skipHiddenGroups) }
                graph.appScope.launch { graph.playlists.syncAll() } // the change shows after a reload
            }
        }, tag = "setting_skip_hidden")
        ToggleRow(t("Update a playlist when switching to it"), settings.updateOnSwitch, { scope.launch { graph.settings.update { it.copy(updateOnSwitch = !it.updateOnSwitch) } } }, tag = "setting_update_on_switch", caption = t("Hidden groups are left out when a playlist loads, guide included: much faster with very big playlists. Showing a group again reloads the playlist."))
        }
    }
}

/** What an update changed, in one to three short lines; the time has seconds, so two updates a minute apart differ. */
private fun updateSummary(r: app.tiviate.data.sync.UpdateReport): String = buildList {
    add(tf("Updated %1\$s: %2\$d channels in %3\$d groups", DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(r.at)), r.channels, r.groups))
    if (r.firstLoad) return@buildList
    if (r.newGroups.isNotEmpty()) add(tf("New groups: %s", (r.newGroups + listOfNotNull("…".takeIf { r.newGroupCount > r.newGroups.size })).joinToString(", ")))
    if (r.added != 0 || r.removed != 0) add(tf("%1\$d channels added, %2\$d removed", r.added, r.removed))
    if (!r.changed) add(t("Nothing changed at the provider since the last update."))
}.joinToString("\n")

@Composable
private fun PlaylistCard(index: Int, p: PlaylistEntity, active: Boolean, movable: Boolean, onDelete: () -> Unit, onUse: () -> Unit, deleteFocus: FocusRequester? = null) {
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    var channels by remember(p.id) { mutableStateOf<Int?>(null) }
    var account by remember(p.id) { mutableStateOf<XtreamAccount?>(null) }
    // From the repository, not this card: still true after Settings was left and opened again during an update.
    val syncing = p.id in graph.playlists.updating.collectAsStateWithLifecycle().value
    val report = graph.playlists.lastUpdates.collectAsStateWithLifecycle().value[p.id]
    var namesEditor by remember(p.id) { mutableStateOf(false) }
    // Choose countries (an imd-tv idea, 0.7.4): offered when the groups name two countries or more.
    var choosingCountries by remember { mutableStateOf(false) }
    // Closing the countries list: the focus returns to its row.
    val countriesRow = remember { FocusRequester() }
    var backToCountries by remember { mutableStateOf(false) }
    LaunchedEffect(backToCountries) { if (backToCountries) { refocusRow(countriesRow); backToCountries = false } }
    val countries by produceState(emptyMap<String, List<String>>(), p.id, p.lastSyncAt) {
        value = graph.channels.allGroups(p.id).first().mapNotNull { g -> app.tiviate.core.match.GroupCountry.of(g.name)?.let { it to g.name } }
            .groupBy({ it.first }, { it.second })
    }
    if (choosingCountries) CountriesDialog(p.id, countries) { choosingCountries = false; backToCountries = true }
    // What to load (an imd-tv idea, 0.7.4): only accounts with films and series offer it.
    var loadChoices by remember { mutableStateOf(false) }
    val hasLibrary = remember(p) { p.type == app.tiviate.data.db.PlaylistType.STALKER || runCatching { app.tiviate.data.LibraryRepository.libraryCreds(p) }.getOrNull() != null }
    fun setLoad(live: Boolean = p.loadLive, movies: Boolean = p.loadMovies, series: Boolean = p.loadSeries) = graph.appScope.launch {
        graph.playlists.setLoad(p.id, live, movies, series)
        graph.playlists.sync(p.id).collect { }
    }
    var prefixes by remember(p.id, p.namePrefixes) { mutableStateOf(p.namePrefixes.orEmpty()) }
    var suffixes by remember(p.id, p.nameSuffixes) { mutableStateOf(p.nameSuffixes.orEmpty()) }
    LaunchedEffect(p.id, p.lastSyncAt) {
        channels = graph.playlists.channelCount(p.id)
        if (p.type == PlaylistType.XTREAM) account = graph.playlists.xtreamAccount(p.id)
    }
    val typeIcon = when (p.type) {
        PlaylistType.M3U_URL -> Icons.Rounded.Link
        PlaylistType.M3U_FILE -> Icons.Rounded.FolderOpen
        PlaylistType.XTREAM -> Icons.Rounded.Dns
        PlaylistType.STALKER -> Icons.Rounded.Router
    }
    // Design A: the playlist is one panel of rows in the Settings list (they group by themselves): what it is first,
    // then each action as a row with a › that Down reaches, instead of a block of small buttons.
    // Minimalist: no gradient badge, the name smaller, and Active / Off as plain coloured words instead of pills.
    val minimal = Tokens.minimal
    Column(Modifier.fillMaxWidth().layoutId(GroupedRow).padding(if (minimal) Tokens.RowPadH else 16.dp), verticalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!minimal) Box(Modifier.size(48.dp).background(Tokens.BrandGradient, CircleShape), contentAlignment = Alignment.Center) {
                Icon(typeIcon, contentDescription = null, tint = Tokens.Text, modifier = Modifier.size(24.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(p.name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = if (minimal) 17.sp else 19.sp, fontWeight = if (minimal) FontWeight.SemiBold else FontWeight.Bold))
                    if (minimal) {
                        if (active) Text(t("Active"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold))
                        if (!p.enabled) Text(t("Off"), style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.SemiBold), modifier = Modifier.testTag("playlist_off_$index"))
                    } else {
                    if (active) Text(t("Active"), style = TextStyle(color = Tokens.Background, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold), modifier = Modifier.background(Tokens.Cyan, Tokens.PillShape).padding(horizontal = 10.dp, vertical = 2.dp))
                    if (!p.enabled) Text(t("Off"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Bold), modifier = Modifier.background(Tokens.TextSecondary.copy(alpha = 0.35f), Tokens.PillShape).padding(horizontal = 10.dp, vertical = 2.dp).testTag("playlist_off_$index"))
                    }
                }
                Text(
                    when (p.type) {
                        PlaylistType.M3U_URL -> t("M3U link")
                        PlaylistType.M3U_FILE -> t("Local file")
                        PlaylistType.XTREAM -> t("Xtream Codes")
                        PlaylistType.STALKER -> t("Stalker portal")
                    },
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
        }
        // Minimalist: the facts as plain icon-and-text items, no chips.
        val chip: @Composable (ImageVector, String, Color) -> Unit = { icon, text, tint -> if (minimal) PlainFact(icon, text, tint) else InfoChip(icon, text, tint) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(if (minimal) 16.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(if (minimal) 4.dp else 8.dp)) {
            channels?.let { chip(Icons.Rounded.LiveTv, "$it", Tokens.TextSecondary) }
            p.lastSyncAt?.let { chip(Icons.Rounded.Sync, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)), Tokens.TextSecondary) }
            account?.let { a ->
                a.status?.let { chip(Icons.Rounded.VerifiedUser, it, if (it.equals("Active", ignoreCase = true)) Tokens.Cyan else Tokens.Danger) }
                a.expiresAtMs?.let { exp ->
                    val days = ((exp - System.currentTimeMillis()) / 86_400_000L).coerceAtLeast(0)
                    chip(Icons.Rounded.Event, tf("Expires %s", DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(exp))) + "  ·  $days d", if (days < 7) Tokens.Danger else Tokens.TextSecondary)
                }
                a.maxConnections?.let { chip(Icons.Rounded.Devices, "${a.activeConnections ?: 0}/$it", Tokens.TextSecondary) }
            }
        }
        p.lastError?.let { Text(it, style = TextStyle(color = Tokens.Danger, fontSize = Tokens.CaptionSize)) }
    }
    if (!active && p.enabled) NavRow(t("Use this playlist"), onUse, tag = "playlist_use_$index", icon = Icons.Rounded.PlayArrow)
    // The last update's result under the label (viewers could not tell an update ran, r/Tiviate 18 Dec 2026). A
    // caption of this row, not a row of its own: nothing new to focus, and the label keeps its place under the focus.
    NavRow(if (syncing) t("Updating…") else t("Update now"), {
        if (p.id !in graph.playlists.updating.value) graph.appScope.launch { graph.playlists.sync(p.id).collect { } }
    }, tag = "playlist_refresh_$index", icon = Icons.Rounded.Refresh, caption = report?.let { updateSummary(it) }, inlineCaption = true)
    // Back from Edit playlist (Save or Cancel), the focus returns to this row instead of the section list (TV).
    val editRow = remember { FocusRequester() }
    val tv = LocalFormFactor.current == FormFactor.TV
    LaunchedEffect(p.id) { if (tv && SettingsMemory.editedPlaylist == p.id) { SettingsMemory.editedPlaylist = null; focusSoon(editRow) } }
    NavRow(t("Edit"), { SettingsMemory.editedPlaylist = p.id; nav.push(Screen.AddPlaylist(p.type, editId = p.id)) }, tag = "playlist_edit_$index", icon = Icons.Rounded.Edit, modifier = Modifier.focusRequester(editRow))
    NavRow(t("Names editor"), { namesEditor = !namesEditor }, tag = "playlist_names_$index", icon = Icons.Rounded.TextFields, expanded = namesEditor)
    if (namesEditor) {
        Caption(t("Remove these from the start and end of channel names, separated by commas — for example \"UK:, IN |\" and \"| FHD, HEVC\"."))
        RowInset { TvTextField(t("Prefixes to remove"), prefixes, { prefixes = it }, tag = "names_prefixes_$index") }
        RowInset { TvTextField(t("Suffixes to remove"), suffixes, { suffixes = it }, tag = "names_suffixes_$index") }
        RowInset {
            ActionButton(t("Apply"), {
                namesEditor = false
                scope.launch { graph.playlists.setNameEditor(p.id, prefixes, suffixes) }
            }, primary = true, tag = "names_apply_$index")
        }
    }
    if (hasLibrary) {
        NavRow(
            t("What to load"), { loadChoices = !loadChoices }, tag = "playlist_load_$index", icon = Icons.Rounded.Tune,
            caption = if (loadChoices) t("Turn off what you don't watch from this account: it loads faster and uses less storage. The playlist updates now.") else null,
            expanded = loadChoices,
        )
        if (loadChoices) {
            ToggleRow(t("Live TV"), p.loadLive, { setLoad(live = !p.loadLive) }, tag = "playlist_load_live_$index")
            ToggleRow(t("Movies"), p.loadMovies, { setLoad(movies = !p.loadMovies) }, tag = "playlist_load_movies_$index")
            ToggleRow(t("Series"), p.loadSeries, { setLoad(series = !p.loadSeries) }, tag = "playlist_load_series_$index")
        }
    }
    if (countries.size > 1) NavRow(t("Choose countries"), { choosingCountries = true }, tag = "playlist_countries_$index", icon = Icons.Rounded.Public, modifier = Modifier.focusRequester(countriesRow))
    if (!active) NavRow(if (p.enabled) t("Turn off") else t("Turn on"), { scope.launch { graph.playlists.setEnabled(p.id, !p.enabled) } }, tag = "playlist_enabled_$index", icon = Icons.Rounded.PowerSettingsNew)
    if (movable) {
        // Always shown (a no-op at the ends) so the focused row never vanishes on TV.
        NavRow(t("Move up"), { scope.launch { graph.playlists.move(p.id, up = true) } }, tag = "playlist_up_$index", icon = Icons.Rounded.ArrowUpward)
        NavRow(t("Move down"), { scope.launch { graph.playlists.move(p.id, up = false) } }, tag = "playlist_down_$index", icon = Icons.Rounded.ArrowDownward)
    }
    NavRow(t("Delete"), onDelete, tag = "playlist_delete_$index", icon = Icons.Rounded.Delete, danger = true, modifier = if (deleteFocus != null) Modifier.focusRequester(deleteFocus) else Modifier)
    Box(Modifier) // ends this playlist's panel: the next playlist gets its own
}

/** Minimalist's form of an info chip: a small icon and the text, no background. */
@Composable
private fun PlainFact(icon: ImageVector, text: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Text(text, maxLines = 1, style = TextStyle(color = if (tint == Tokens.TextSecondary) Tokens.Text else tint, fontSize = Tokens.CaptionSize))
    }
}

@Composable
internal fun GuideSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val sources by graph.playlists.epgSources.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var url by remember { mutableStateOf("") }
    // The update runs app-wide: coming back to Settings shows it going on instead of offering another (GitHub #44).
    val guide by graph.playlists.guideProgress.collectAsStateWithLifecycle()
    val updating = guide != null
    var unguided by remember { mutableStateOf<List<app.tiviate.data.db.ChannelEntity>?>(null) }
    var assigning by remember { mutableStateOf<app.tiviate.data.db.ChannelEntity?>(null) }
    assigning?.let { ch ->
        SettingsOverlay {
        app.tiviate.ui.organise.AssignGuideDialog(ch, onDismiss = { assigning = null }) {
            assigning = null
            scope.launch { unguided = graph.db.channels().withoutGuide(ch.playlistId) }
        }
        }
        return
    }
    val manualSources = sources.count { it.origin == EpgOrigin.MANUAL }
    SectionColumn {
        val context = androidx.compose.ui.platform.LocalContext.current
        Part("tg_sources") {
        SectionOnlyHeading(t("TV guide sources"))
        Caption(t("The guide from your playlist is added automatically. Add more XMLTV links (plain, .gz or .xz) to fill gaps."))
        // Design A: one panel per guide. Its switch turns it on or off (GitHub #54: the playlist's own guide can step
        // aside for one the viewer added); the rows under it adjust, rename, remove and order it.
        sources.forEach { s ->
            val updated = s.lastSyncAt?.let { tf("Updated %s", DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))) } ?: t("Not updated yet")
            ToggleRow(
                s.name + if (s.origin == EpgOrigin.AUTO) "  (from playlist)" else "",
                s.enabled,
                { scope.launch { graph.playlists.setEpgSourceEnabled(s.id, !s.enabled, settings.looseGuideMatch, settings.guideIdOnly) } },
                tag = "epg_enabled_${s.id}",
                // A playlist's guide can be a list of many links: the first, and how many more (all of them filled a phone's screen).
                caption = s.url.split(',').map { it.trim() }.filter { it.isNotEmpty() }.let { links ->
                    XtreamUrls.redact(links.firstOrNull() ?: s.url) + if (links.size > 1) "  +${links.size - 1}" else ""
                } + "\n" + updated,
                // The link and the update time are information: they stay under the name in Minimalist too.
                inlineCaption = true,
            )
            s.lastError?.let { InfoRow(t(it), color = Tokens.Danger) } // known errors are translated
            // A guide in the wrong time zone: move all its programmes by an hour at a time.
            StepperRow(
                tf("Time offset: %s", offsetLabel(s.timeOffsetMin)), "epg_offset_${s.id}",
                "−1 h", "epg_offset_minus_${s.id}", { scope.launch { graph.channels.setEpgOffset(s.id, s.timeOffsetMin - 60) } },
                "+1 h", "epg_offset_plus_${s.id}", { scope.launch { graph.channels.setEpgOffset(s.id, s.timeOffsetMin + 60) } },
            )
            var renaming by remember(s.id) { mutableStateOf(false) }
            var newName by remember(s.id, s.name) { mutableStateOf(s.name) }
            // The field takes the focus when it opens (the Rename row it replaces had it).
            val nameField = remember(s.id) { FocusRequester() }
            LaunchedEffect(renaming) { if (renaming) focusSoon(nameField) }
            if (renaming) {
                RowInset { TvTextField(t("Source name"), newName, { newName = it }, Modifier.focusRequester(nameField), tag = "epg_name_${s.id}") }
                RowInset { ActionButton(t("Save name"), { renaming = false; scope.launch { graph.playlists.renameEpgSource(s.id, newName) } }, tag = "epg_name_save_${s.id}") }
            } else {
                NavRow(t("Rename"), { renaming = true }, tag = "epg_rename_${s.id}")
            }
            // Sedate TV (round 6): Remove asks first, with the focus on Cancel.
            var confirmRemove by remember(s.id) { mutableStateOf(false) }
            if (s.origin == EpgOrigin.MANUAL) NavRow(t("Remove"), { confirmRemove = true }, tag = "epg_remove_${s.id}", danger = true)
            if (confirmRemove) ConfirmQuestion(
                t("Remove This Guide Source?"), t("Its programs are removed from the TV guide."), t("Remove"), "epg_remove_question_${s.id}",
                onConfirm = { confirmRemove = false; scope.launch { graph.playlists.deleteEpgSource(s.id) } },
                onCancel = { confirmRemove = false },
            )
            if (s.origin == EpgOrigin.MANUAL && manualSources > 1) {
                NavRow(t("Move up"), { scope.launch { graph.playlists.moveEpgSource(s.id, up = true) } }, tag = "epg_up_${s.id}")
                NavRow(t("Move down"), { scope.launch { graph.playlists.moveEpgSource(s.id, up = false) } }, tag = "epg_down_${s.id}")
            }
            Box(Modifier) // ends this guide's panel: the next guide gets its own
        }
        if (manualSources > 1) Caption(t("When two guide links have the same channel, the higher one wins (from the next guide update)."))
        Row(Modifier.fillMaxWidth().rowInset(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvTextField(t("Add a guide link"), url, { url = it }, Modifier.weight(1f), tag = "epg_url", hint = "http://…/guide.xml.gz")
            ActionButton(t("Add"), {
                val link = url.trim()
                if (link.startsWith("http", ignoreCase = true)) scope.launch { graph.playlists.addEpgSource(link); url = "" }
            }, Modifier.padding(bottom = 4.dp), tag = "epg_add")
        }
        NavRow(guide?.let { g -> g.percent?.let { tf("Updating guide… %d%%", it) } ?: tf("Updating guide… %d programmes", g.programmes) } ?: t("Update guide now"), {
            val pid = settings.activePlaylistId ?: return@NavRow
            // GitHub #106: a link typed but not added was left out of the update, and nowhere in the list.
            val link = url.trim().takeIf { it.startsWith("http", ignoreCase = true) }
            if (link != null) url = ""
            if (!updating) graph.appScope.launch {
                link?.let { graph.playlists.addEpgSource(it) }
                runCatching { graph.playlists.refreshGuide(pid) }
            }
        }, tag = "epg_refresh")
        settings.activePlaylistId?.let { pid ->
            NavRow(if (unguided == null) t("Channels without a guide") else t("Hide the list"), {
                scope.launch { unguided = if (unguided == null) graph.db.channels().withoutGuide(pid) else null }
            }, tag = "epg_unguided")
            NavRow(t("Clear guide data"), {
                if (!updating) graph.appScope.launch { runCatching { graph.playlists.clearGuide(pid) } }
            }, tag = "epg_clear", caption = t("Clear guide data removes every programme and loads the guide again: it helps when the guide shows old or wrong programmes."))
            unguided?.let { list ->
                Caption(if (list.isEmpty()) t("Every channel has a guide.") else tf("%d channels have no guide. OK picks one by hand.", list.size))
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(Modifier.rowInset(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // shortcut: the first 300 only, so a huge unmatched playlist can't freeze Settings; a paged list if anyone needs more.
                    list.take(300).forEach { ch -> ActionButton(ch.name, { assigning = ch }, tag = "unguided_${ch.id}") }
                }
            }
        }
        }
        Part("tg_upd_h") {
        Heading(t("Updates"))
        }
        Part("tg_past") {
        ValueRow(t("Keep past programmes for"), if (settings.epgPastDays == 1) "1 day" else "${settings.epgPastDays} days", "setting_epg_past_days") {
            scope.launch { graph.settings.update { it.copy(epgPastDays = listOf(1, 2, 3, 7).after(it.epgPastDays)) } }
        }
        ToggleRow(t("Programme descriptions"), settings.guideDescriptions, { scope.launch { graph.settings.update { it.copy(guideDescriptions = !it.guideDescriptions) } } }, tag = "setting_guide_descriptions", caption = t("Off keeps only programme titles: the guide loads faster and takes less space. Applies at the next guide update."))
        }
        Part("tg_rem_lead") {
        ValueRow(t("Reminders come before the start"), tf("%d min", settings.reminderLeadMinutes), "setting_reminder_lead") {
            scope.launch { graph.settings.update { it.copy(reminderLeadMinutes = listOf(1, 2, 5, 10, 15).after(it.reminderLeadMinutes)) } }
        }
        }
        Part("tg_phone_min") {
        // GitHub #89 (trmdi): phones and tablets choose how much time the guide shows; less time, wider tiles.
        if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) {
            ValueRow(t("Time shown in the guide"), tf("%d min", settings.phoneGuideMinutes), "setting_phone_guide_minutes") {
                scope.launch { graph.settings.update { it.copy(phoneGuideMinutes = app.tiviate.ui.phone.nextPhoneGuideMinutes(it.phoneGuideMinutes)) } }
            }
        }
        }
        Part("tg_rem") {
        // GitHub #94: a reminder nobody answers switches to its channel when the programme starts.
        ToggleRow(t("Switch to the channel when it starts"), settings.reminderAutoSwitch, { scope.launch { graph.settings.update { it.copy(reminderAutoSwitch = !it.reminderAutoSwitch) } } }, tag = "setting_reminder_auto_switch")
        // My reminders: the ones still to come; OK cancels one.
        val upcoming = app.tiviate.data.Reminders.all(settings).filter { it.startMs > System.currentTimeMillis() }
        if (upcoming.isNotEmpty()) {
            Caption(t("Your reminders (OK cancels one):"))
            val timeFormat = android.text.format.DateFormat.getTimeFormat(context)
            val dateFormat = android.text.format.DateFormat.getMediumDateFormat(context)
            upcoming.forEach { r ->
                val day = java.util.Date(r.startMs)
                RowInset {
                    ActionButton("${dateFormat.format(day)} ${timeFormat.format(day)}  ·  ${r.channelName}  ·  ${r.title}", {
                        scope.launch { app.tiviate.data.Reminders.cancel(context, graph.settings, r) }
                    }, tag = "reminder_row_${r.startMs}")
                }
            }
        }
        }
        Part("tg_upd") {
        ToggleRow(t("Update the guide when Tiviate starts"), settings.updateOnStart, { scope.launch { graph.settings.update { it.copy(updateOnStart = !it.updateOnStart) } } }, tag = "setting_update_on_start")
        ValueRow(t("Update the guide every"), tf("%d hours", settings.updateIntervalHours), "setting_update_interval") {
            val next = listOf(6, 12, 24).after(settings.updateIntervalHours)
            scope.launch { graph.settings.update { it.copy(updateIntervalHours = next) } }
            graph.appScope.launch(kotlinx.coroutines.Dispatchers.IO) { SyncScheduler.schedulePeriodic(context, next) }
        }
        }
    }
}

/**
 * Scores and fixtures from ESPN (off until turned on), the leagues to show and the teams followed. The first league
 * change keeps the country's leagues as the viewer's own list, with that one changed.
 */
@Composable
internal fun SportsSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    fun update(transform: (AppSettings) -> AppSettings) = scope.launch { graph.settings.update(transform) }
    val country = remember { java.util.Locale.getDefault().country }
    val follows = app.tiviate.data.SportsScores.followed(settings)
    // A team stays listed (shown off) until the section closes: OK on it doesn't take the focus away with the row.
    var shownTeams by remember { mutableStateOf(emptyList<app.tiviate.data.FollowedTeam>()) }
    LaunchedEffect(follows) { shownTeams = (shownTeams + follows).distinct() }
    SectionColumn {
        ToggleRow(t("Show Sports"), settings.showSports, { update { it.copy(showSports = !it.showSports) } }, tag = "setting_show_sports", caption = t("Off takes Sports out of the menus and the games out of an empty Search. Turn it back on here."))
        if (!settings.showSports) return@SectionColumn
        ToggleRow(t("Scores and fixtures from the internet"), settings.sportsScores, { update { it.copy(sportsScores = !it.sportsScores) } }, tag = "setting_sports_scores", caption = t("Downloads public scores and schedules from ESPN for the leagues below, only while Sports is open. ESPN sees your IP address, the app and Android versions, and which leagues and days are asked for. Nothing about your channels or playlists is sent.") + " " + t("On phones, Sports is at the top of Search, so scores load there too."))
        if (settings.sportsScores) {
            ToggleRow(t("Best quality first"), settings.sportsBestQuality, { update { it.copy(sportsBestQuality = !it.sportsBestQuality) } }, tag = "setting_sports_best_quality", caption = t("A game's channels list 4K first, then FHD, HD and SD, as their names say."))
            ValueRow(t("Hide scores"), settings.sportsHideScores.label, "setting_sports_hide_scores", caption = t("Spoiler-free: scores stay hidden until you ask. OK on a finished game, or hold OK on any game, shows its score.")) {
                update { it.copy(sportsHideScores = app.tiviate.data.ScoreSpoilers.entries.after(it.sportsHideScores)) }
            }
            ToggleRow(t("Goal alerts for my teams"), settings.goalAlerts, { update { it.copy(goalAlerts = !it.goalAlerts) } }, tag = "setting_goal_alerts", caption = t("While Tiviate is open, a goal of a team you follow (football, hockey) shows for a few seconds over any screen."))
            ToggleRow(t("Preview a game while choosing"), settings.sportsPreview, { update { it.copy(sportsPreview = !it.sportsPreview) } }, tag = "setting_sports_preview", caption = t("Resting on a live game for a moment plays its channel beside the scores."))
            Heading(t("Leagues"))
            val picked = app.tiviate.data.SportsScores.leagues(settings, country)
            app.tiviate.core.sports.Leagues.ALL.groupBy { it.group }.forEach { (group, leagues) ->
                Caption(t(group))
                leagues.forEach { l ->
                    ToggleRow(t(l.name), l.id in picked, {
                        update { s -> app.tiviate.data.SportsScores.leagues(s, country).let { now -> s.copy(sportsLeagues = if (l.id in now) now - l.id else now + l.id) } }
                    }, tag = "setting_league_${l.id}")
                }
            }
            Heading(ts("Teams you follow", "sports_heading"))
            if (shownTeams.isEmpty()) Caption(t("None yet: in Sports, hold OK on a game to follow a team."))
            shownTeams.forEach { team ->
                val league = app.tiviate.core.sports.Leagues.byId(team.league)?.name?.let(::t) ?: team.league
                ToggleRow("${team.name} · $league", team in follows, {
                    update { s -> s.copy(sportsTeams = if (team.stored in s.sportsTeams) s.sportsTeams - team.stored else s.sportsTeams + team.stored) }
                }, tag = "setting_team_${team.league}:${team.teamId}")
            }
        }
    }
}

@Composable
internal fun PlayerSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    fun update(transform: (AppSettings) -> AppSettings) = scope.launch { graph.settings.update(transform) }
    SectionColumn {
        Part("pb_top") {
        // Discussion #83: related options together, the rarely needed ones folded away (Advanced, at the end).
        val label = settings.bufferPreset.label
        ValueRow(t("Buffer size"), label, "setting_buffer", caption = t("A bigger buffer helps if channels often pause to load; a smaller one changes channels faster on a good connection.")) {
            update { it.copy(bufferPreset = nextPreset(it.bufferPreset)) }
        }
        ToggleRow(t("Always highest quality"), settings.highestQuality, { update { it.copy(highestQuality = !it.highestQuality) } }, tag = "setting_highest_quality", caption = t("Off: automatic — the quality follows your connection."))
        ToggleRow(t("Black screen while switching channels"), settings.blackOnSwitch, { update { it.copy(blackOnSwitch = !it.blackOnSwitch) } }, tag = "setting_black")
        }
        Part("pb_pic_h") {
        Heading(t("Picture and sound"))
        }
        Part("pb_pic") {
        // Sedate live-speed: Off, Only when seamless, Always (was an on/off switch, which meant Always).
        ValueRow(t("Match TV refresh rate to video"), settings.refreshRateMatch.label, "setting_afr", caption = t("Switches the TV to each channel's frame rate (50 Hz for 25 or 50 fps, 60 Hz for 30 or 60 fps) after it has played for two seconds. Only when seamless never blanks the screen. Always may blank it for a moment.")) {
            update { it.copy(refreshRateMatch = app.tiviate.data.RefreshRateMatch.entries[(it.refreshRateMatch.ordinal + 1) % app.tiviate.data.RefreshRateMatch.entries.size]).let { n -> n.copy(matchRefreshRate = n.refreshRateMatch != app.tiviate.data.RefreshRateMatch.OFF) } }
        }
        ToggleRow(t("Prefer surround sound (5.1/7.1) when a channel has it"), settings.preferSurround, { update { it.copy(preferSurround = !it.preferSurround) } }, tag = "setting_surround")
        ToggleRow(t("Upmix stereo to 5.1"), settings.stereoUpmix, { update { it.copy(stereoUpmix = !it.stereoUpmix) } },
            tag = "setting_stereo_upmix", caption = t("Requires 5.1 PCM output. Passthrough skips the effect. Tunneling is suspended while upmix is on."))
        ToggleRow(t("Audio passthrough (Dolby, DTS)"), settings.audioPassthrough, { update { it.copy(audioPassthrough = !it.audioPassthrough) } }, tag = "setting_passthrough", caption = t("Surround sound goes to the TV, soundbar or receiver as it is, when it can take it. Turn off if one gives no sound: Tiviate then decodes it."))
        ValueRow(t("Audio sync"), app.tiviate.ui.player.audioSyncLabel(settings.audioOffsetMs), "setting_audio_sync") {
            update { it.copy(audioOffsetMs = listOf(0, 50, 100, 150, 200, 300, 400, 500, -500, -400, -300, -200, -150, -100, -50).after(it.audioOffsetMs)) }
        }
        }
        Part("pb_live_h") {
        Heading(t("Live TV and the archive"))
        }
        Part("pb_live") {
        ToggleRow(t("Rewind live TV"), settings.liveRewind, { update { it.copy(liveRewind = !it.liveRewind) } }, tag = "setting_live_rewind")
        if (settings.liveRewind) {
            ValueRow(t("Keep the last"), tf("%d min", settings.liveRewindMinutes), "setting_live_rewind_minutes") {
                update { it.copy(liveRewindMinutes = listOf(15, 30, 60, 120).after(it.liveRewindMinutes)) }
            }
            // Sedate rewind-channels: recent channels left behind keep their rewind buffer.
            ValueRow(
                t("Channels kept for rewind"), if (settings.rewindChannels == 0) t("Off") else settings.rewindChannels.toString(), "setting_rewind_channels",
                caption = t("Each kept channel uses one more connection to the provider."),
            ) {
                update { it.copy(rewindChannels = app.tiviate.player.RewindKeepPolicy.CHANNEL_CHOICES.after(it.rewindChannels)) }
            }
            if (settings.rewindChannels > 0) {
                ValueRow(t("Keep for"), settings.rewindKeepSec.let { if (it < 60) tf("%d s", it) else tf("%d min", it / 60) }, "setting_rewind_keep_for") {
                    update { it.copy(rewindKeepSec = app.tiviate.player.RewindKeepPolicy.KEEP_FOR_SECONDS.after(it.rewindKeepSec)) }
                }
            }
        }
        Footnote(t("Pause and go back on any live channel: Tiviate keeps the last minutes on the device while you watch (about 1 GB an hour in HD). Channels take a moment longer to start."))
        // GitHub #53: how far Left/Right skip in the archive (to jump past adverts).
        ValueRow(t("Skip with Left/Right in the archive"), settings.archiveSkipSec.let { if (it < 60) tf("%d s", it) else tf("%d min", it / 60) }, "setting_archive_skip") {
            update { it.copy(archiveSkipSec = listOf(5, 10, 15, 30, 60, 120, 300).after(it.archiveSkipSec)) }
        }
        // Sedate reddit-fixes (report A): how long a live channel's picture may stand still before it reconnects by itself.
        ValueRow(t("Reconnect a stalled channel after"), settings.stallReconnect.label, "setting_stall_reconnect", caption = t(app.tiviate.player.StallReconnect.CAPTION)) {
            update { it.copy(stallReconnect = app.tiviate.data.StallReconnectWait.entries.after(it.stallReconnect)) }
        }
        ToggleRow(t("Play from another playlist when a channel can't play"), settings.failoverToOtherPlaylists, { update { it.copy(failoverToOtherPlaylists = !it.failoverToOtherPlaylists) } }, tag = "setting_failover")
        ToggleRow(t("Play a channel's repeats as its sources"), settings.repeatsAsSources, { update { it.copy(repeatsAsSources = !it.repeatsAsSources) } }, tag = "setting_repeats_as_sources", caption = t("Multi-source lists (one channel listed with several links) show one row; the player's Sources option picks a link."))
        // Only with repeats as sources: the player looks up a channel's other links then.
        if (settings.repeatsAsSources) {
            ToggleRow(t("Try the channel's other sources in the same list"), settings.failoverWithinPlaylist, { update { it.copy(failoverWithinPlaylist = !it.failoverWithinPlaylist) } }, tag = "setting_failover_siblings", caption = t("Multi-source lists (one channel listed with several links) play the next link when one fails."))
        }
        // A TV switched off while the box plays on holds a provider connection all night (off by default).
        ValueRow(
            t("Ask if you are still watching"),
            settings.stillWatchingLiveHours.let { if (it <= 0) t("Off") else tf("%d hours", it) }, "setting_still_watching_live",
            caption = t("After this long without a key press, live TV asks, and stops after a minute without an answer. This frees the provider's connection."),
        ) {
            update { it.copy(stillWatchingLiveHours = app.tiviate.player.StillWatchingLive.HOURS.after(it.stillWatchingLiveHours)) }
        }
        }
        Part("pb_film_h") {
        Heading(t("Films and series"))
        }
        Part("pb_film") {
        ToggleRow(t("Speed button for films and episodes"), settings.filmSpeed, { update { it.copy(filmSpeed = !it.filmSpeed) } }, tag = "setting_film_speed", caption = t("Play films and episodes from 0.5× to 2×. Live channels always play at normal speed."))
        ToggleRow(t("Play the next episode automatically"), settings.autoNextEpisode, { update { it.copy(autoNextEpisode = !it.autoNextEpisode) } }, tag = "setting_auto_next")
        }
        Part("pb_more") {
        Heading(t("More"))
        // Reddit (dberthia): more Multi-view layouts. Sedate TV: OK steps through all twelve (the drawn picker is in multi-view).
        val multiLayout = app.tiviate.ui.player.MultiViewLayouts.of(settings)
        ValueRow(t("Multi-view"), t(multiLayout.label), "setting_multiview_layout") {
            update { s -> app.tiviate.ui.player.MultiViewLayouts.let { it.choose(s, it.after(it.of(s))) } }
        }
        // Sofiane: channels go straight to the player picked the first time; turning this off forgets it (the next pick asks again).
        val externalContext = androidx.compose.ui.platform.LocalContext.current
        ToggleRow(t("Always open channels in another player"), settings.alwaysExternalPlayer, { app.tiviate.player.ExternalPlayer.forget(externalContext); update { it.copy(alwaysExternalPlayer = !it.alwaysExternalPlayer) } }, tag = "setting_external")
        ToggleRow(t("Picture-in-picture when Home is pressed"), settings.pipOnHome, { update { it.copy(pipOnHome = !it.pipOnHome) } }, tag = "setting_pip_home")
        }
        Part("pb_mobile") {
        // Swipes need a touch screen; a TV remote has none (review of PR #60).
        if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) {
            ToggleRow(t("Brightness and volume gestures"), settings.touchSideGestures, { update { it.copy(touchSideGestures = !it.touchSideGestures) } }, tag = "setting_touch_gestures", caption = t("Phones and tablets: swipe up/down in the left quarter of the screen to change brightness and in the right quarter for volume; the middle of the screen still changes channels."))
            // Discussion #69 (AlexYangYH): turning the phone works also with its rotation lock on.
            ToggleRow(t("Turn with the device, even with auto-rotate off"), settings.followTilt, { update { it.copy(followTilt = !it.followTilt) } }, tag = "setting_follow_tilt", caption = t("Sideways goes fullscreen and upright brings back the list and the TV guide, whatever the rotation lock says."))
            // GitHub #73: the clock and battery stay in view; fullscreen video still hides them.
            ToggleRow(t("Show the status bar when the phone is upright"), settings.statusBarUpright, { update { it.copy(statusBarUpright = !it.statusBarUpright) } }, tag = "setting_status_bar")
        }
        // Phones and tablets only: on TVs it would lag and fail.
        if (app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV) {
            val bgContext = androidx.compose.ui.platform.LocalContext.current
            // Android 13+: the notification with play/pause and stop needs this permission.
            val askNotifications = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
            ToggleRow(t("Keep playing in the background"), settings.backgroundPlayback, {
                val turningOn = !settings.backgroundPlayback
                update { it.copy(backgroundPlayback = !it.backgroundPlayback) }
                if (turningOn && android.os.Build.VERSION.SDK_INT >= 33 &&
                    bgContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }, tag = "setting_background_playback", caption = t("Leaving Tiviate or turning the screen off keeps the sound playing, with play/pause in the notification."))
        }
        }
        Part("pb_substyle") {
        val captionContext = androidx.compose.ui.platform.LocalContext.current
        NavRow(t("Subtitle style (TV settings)"), {
            runCatching { captionContext.startActivity(android.content.Intent(android.provider.Settings.ACTION_CAPTIONING_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }, tag = "setting_caption_style", caption = t("Subtitles use the size, colour and background chosen in the TV's caption settings."))
        }
        Part("pb_all") {
        Heading(t("For all channels"))
        ValueRow(
            t("Audio language"),
            settings.preferredAudioLanguage?.let { java.util.Locale.forLanguageTag(it).displayLanguage.ifBlank { it } } ?: t("Not set"),
            "setting_audio_lang",
        ) { if (settings.preferredAudioLanguage != null) update { it.copy(preferredAudioLanguage = null) } }
        Footnote(t("Choose it while watching: Down → Audio → \"Use this language for all channels\". OK here clears it."))
        ToggleRow(t("Subtitles on"), settings.subtitlesForAll, { update { it.copy(subtitlesForAll = !it.subtitlesForAll) } }, tag = "setting_subs_all")
        ToggleRow(t("Subtitles on for English channels"), settings.englishSubtitles, { update { it.copy(englishSubtitles = !it.englishSubtitles) } }, tag = "setting_subs_english")
        ValueRow(t("Display mode"), settings.displayMode.label, "setting_display_mode") { update { it.copy(displayMode = DisplayMode.entries.after(it.displayMode)) } }
        ValueRow(t("Zoom"), "${settings.zoomPercent}%", "setting_zoom") { update { it.copy(zoomPercent = listOf(100, 110, 120, 130, 140, 150).after(it.zoomPercent)) } }
        }
        // For a channel that plays without sound or a picture that turns green: most never need these.
        Part("pb_adv") {
        Folded(t("Advanced"), "setting_playback_advanced") {
            ToggleRow(t("Prefer software video decoder"), settings.preferSoftwareDecoder, { update { it.copy(preferSoftwareDecoder = !it.preferSoftwareDecoder) } }, tag = "setting_software")
            ToggleRow(t("Prefer software audio decoder"), settings.preferSoftwareAudio, { update { it.copy(preferSoftwareAudio = !it.preferSoftwareAudio) } }, tag = "setting_software_audio", caption = t("Turn on if a channel plays without sound or the sound stutters."))
            ToggleRow(t("Tunneled playback"), settings.tunneling, { update { it.copy(tunneling = !it.tunneling) } }, tag = "setting_tunneling")
            ToggleRow(t("Use TextureView for the video"), settings.videoTextureView, { update { it.copy(videoTextureView = !it.videoTextureView) } }, tag = "setting_texture_view", caption = t("Keeps the last picture on screen while switching (some TVs turn green without it); may cost HDR or overlays on others."))
            // Sedate TV shows this one under Live TV & Catch-up (below), with a help line, and API Keys here.
            if (LocalParts.current == null) ToggleRow(t("Try catch-up even when the playlist says nothing about it"), settings.catchupGuess, { update { it.copy(catchupGuess = !it.catchupGuess) } }, tag = "setting_catchup_guess")
            if (LocalParts.current != null) SedateApiKeysRow()
            app.tiviate.ui.diag.PlaybackDiagSettingsRows() // Sedate playback-diag: Test This Channel, Recent Playback Problems
        }
        }
        OnlyInPart("pb_catchup_guess") {
            ToggleRow(t("Try catch-up even when the playlist says nothing about it"), settings.catchupGuess, { update { it.copy(catchupGuess = !it.catchupGuess) } }, tag = "setting_catchup_guess", caption = t(SedateCopy.CATCHUP_GUESS_HELP))
        }
    }
}

/** A group of options folded away until opened (discussion #83: the rarely needed ones out of the way). */
@Composable
internal fun Folded(title: String, tag: String, content: @Composable () -> Unit) {
    // Sedate TV (round 6): a fold stays open while a page it leads to is open (Playback > Advanced > API Keys), so Back
    // lands on the row that opened it.
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(BuildConfig.SEDATE && tag in SettingsNav.openFolds) }
    // Minimalist: a compact row with the title at body size.
    val minimal = Tokens.minimal
    FocusSurface(onClick = { open = !open; if (BuildConfig.SEDATE) { if (open) SettingsNav.openFolds += tag else SettingsNav.openFolds -= tag } }, modifier = Modifier.fillMaxWidth().padding(top = if (minimal) 4.dp else 8.dp).heightIn(min = rowMinHeight()).testTag(tag), container = Color.Transparent, shape = Tokens.RowShape) {
        Row(rowCentre().fillMaxWidth().padding(horizontal = Tokens.RowPadH, vertical = if (minimal) Tokens.RowPadV else 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, modifier = Modifier.weight(1f), style = TextStyle(color = Tokens.Text, fontSize = if (minimal) Tokens.BodySize else 17.sp, fontWeight = if (minimal) FontWeight.SemiBold else FontWeight.Bold))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = Tokens.TextSecondary)
        }
    }
    if (open) content()
}

private fun nextPreset(p: BufferPreset) = BufferPreset.entries[(p.ordinal + 1) % BufferPreset.entries.size]

/** The launcher icon (TV or player styles); the one picked shows once Tiviate leaves the screen (see AppIcons). */
@Composable
private fun AppIconPicker() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val shown = remember { app.tiviate.AppIcons.current(context) }
    var picked by remember { mutableStateOf(app.tiviate.AppIcons.pending(context) ?: shown) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.Gap), verticalArrangement = Arrangement.spacedBy(Tokens.Gap)) {
        app.tiviate.AppIcons.all.forEach { c ->
            val selected = c == picked
            FocusSurface(
                onClick = { app.tiviate.AppIcons.choose(context, c); picked = c },
                modifier = Modifier.testTag("app_icon_${c.key}")
                    .then(if (selected) Modifier.border(if (Tokens.minimal) 1.dp else 1.5.dp, Tokens.Cyan, Tokens.SmallShape) else Modifier),
                container = if (selected) Tokens.Selected else Tokens.Surface,
                shape = Tokens.SmallShape,
            ) {
                Column(Modifier.width(96.dp).padding(if (Tokens.minimal) 6.dp else 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(c.preview), contentDescription = null, modifier = Modifier.size(64.dp))
                    Text(
                        t(c.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = if (selected) Tokens.Cyan else Tokens.Text, fontSize = Tokens.CaptionSize, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                    )
                }
            }
        }
    }
    if (picked != shown) Caption(t("The new icon appears after you leave Tiviate."))
}

@Composable
internal fun AppearanceSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    fun update(transform: (AppSettings) -> AppSettings) = scope.launch { graph.settings.update(transform) }
    SectionColumn {
        Part("ap_look") {
        ValueRow(t("Accent colour"), settings.accent.label, "setting_accent", swatch = androidx.compose.ui.graphics.Color(settings.accent.argb)) { update { it.copy(accent = app.tiviate.data.AccentColor.entries.after(it.accent)) } }
        // Classic keeps the app as it was; Minimalist is the compact, plain look. Applied at once, everywhere.
        // The whole screen restyles: the focus is put back on this row once the new style is in (it fell to the sections).
        val styleRow = remember { FocusRequester() }
        var styleChanged by remember { mutableStateOf(false) }
        LaunchedEffect(settings.uiStyle) { if (styleChanged) { styleChanged = false; focusSoon(styleRow) } }
        ValueRow(t("Style"), settings.uiStyle.label, "setting_ui_style", modifier = Modifier.focusRequester(styleRow)) {
            styleChanged = true
            update { it.copy(uiStyle = app.tiviate.data.UiStyle.entries.after(it.uiStyle)) }
        }
        ValueRow(t("Background"), settings.backgroundTheme.label, "setting_background") { update { it.copy(backgroundTheme = app.tiviate.data.BackgroundTheme.entries.after(it.backgroundTheme)) } }
        ValueRow(t("Font size"), settings.fontSize.label, "setting_font_size") { update { it.copy(fontSize = app.tiviate.data.FontSize.entries.after(it.fontSize)) } }
        }
        Part("ap_guide_font") {
        // Reddit (dberthia): the guide's text apart from the rest of the app.
        ValueRow(t("TV guide font size"), settings.guideFontSize?.label ?: t("Same as the app"), "setting_guide_font_size") {
            update { it.copy(guideFontSize = app.tiviate.ui.guide.nextGuideFontSize(it.guideFontSize)) }
        }
        }
        Part("ap_transp") {
        ValueRow(t("Panel transparency"), "${settings.panelTransparency} %", "setting_transparency") { update { it.copy(panelTransparency = listOf(0, 20, 40, 60).after(it.panelTransparency)) } }
        }
        Part("ap_solid") {
        ToggleRow(t("Solid black info bar"), settings.solidInfoBar, { update { it.copy(solidInfoBar = !it.solidInfoBar) } }, tag = "setting_solid_info_bar")
        }
        Part("ap_anim") {
        ToggleRow(t("Animations"), settings.animations, { update { it.copy(animations = !it.animations) } }, tag = "setting_animations")
        }
        Part("ap_spinner") {
        ToggleRow(t("Loading spinner"), settings.loadingSpinner, { update { it.copy(loadingSpinner = !it.loadingSpinner) } }, tag = "setting_loading_spinner", caption = t("The spinning wheel while a channel opens or changes."))
        }
        Part("ap_channels") {
        Heading(t("Channels"))
        ToggleRow(t("Bigger channel logos"), settings.bigLogos, { update { it.copy(bigLogos = !it.bigLogos) } }, tag = "setting_big_logos")
        ValueRow(t("Logo style"), settings.logoStyle.label, "setting_logo_style") { update { it.copy(logoStyle = app.tiviate.data.LogoStyle.entries.after(it.logoStyle)) } }
        ToggleRow(t("Two-line channel names"), settings.twoLineNames, { update { it.copy(twoLineNames = !it.twoLineNames) } }, tag = "setting_two_line_names")
        ToggleRow(t("Show channel numbers"), settings.showChannelNumbers, { update { it.copy(showChannelNumbers = !it.showChannelNumbers) } }, tag = "setting_show_numbers")
        ToggleRow(t("Prefer the guide's channel logos"), settings.guideLogosFirst, { update { it.copy(guideLogosFirst = !it.guideLogosFirst) } }, tag = "setting_guide_logos_first", caption = t("Off: the playlist's logo comes first and the guide's icon fills in where it has none."))
        val logoContext = androidx.compose.ui.platform.LocalContext.current
        var folderNote by remember { mutableStateOf<String?>(null) }
        val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching { logoContext.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                update { it.copy(logoFolder = uri.toString()) }
            }
        }
        NavRow(
            if (settings.logoFolder == null) t("Choose a logos folder") else t("Change the logos folder"),
            { runCatching { folderPicker.launch(null) }.onFailure { folderNote = ts("This device can't pick a folder.", "logos") } },
            tag = "setting_logo_folder",
            caption = folderNote ?: t("Pictures named like a channel (for example \"BBC One.png\") replace its logo."),
            inlineCaption = folderNote != null,
        )
        if (settings.logoFolder != null) NavRow(t("Stop using the folder"), { update { it.copy(logoFolder = null) } }, tag = "setting_logo_folder_off")
        // Logos and posters load again from the provider: for pictures that changed or broke.
        val imageContext = androidx.compose.ui.platform.LocalContext.current
        var cacheCleared by remember { mutableStateOf(false) }
        NavRow(if (cacheCleared) t("Picture cache cleared") else t("Clear picture cache"), {
            coil3.SingletonImageLoader.get(imageContext).let { it.memoryCache?.clear(); it.diskCache?.clear() }
            cacheCleared = true
        }, tag = "setting_clear_images")
        }
        Part("ap_groups") {
        Heading(t("Groups list"))
        ToggleRow(t("Show \"All channels\""), settings.showAllChannels, { update { it.copy(showAllChannels = !it.showAllChannels) } }, tag = "setting_show_all")
        ToggleRow(t("Show \"Favorites\""), settings.showFavoritesGroup, { update { it.copy(showFavoritesGroup = !it.showFavoritesGroup) } }, tag = "setting_show_favorites")
        ToggleRow(t("Show \"Recent\""), settings.showRecentGroup, { update { it.copy(showRecentGroup = !it.showRecentGroup) } }, tag = "setting_show_recent")
        ToggleRow(t("Show \"Catch-up\": every channel with an archive"), settings.showCatchupGroup, { update { it.copy(showCatchupGroup = !it.showCatchupGroup) } }, tag = "setting_show_catchup", caption = if (BuildConfig.SEDATE) t(SedateCopy.CATCHUP_GROUP_HELP) else null)
        ToggleRow(t("Channel counts beside the groups"), settings.groupCounts, { update { it.copy(groupCounts = !it.groupCounts) } }, tag = "setting_group_counts")
        ToggleRow(t("Playlists as sections in the groups"), settings.playlistSections, { update { it.copy(playlistSections = !it.playlistSections) } }, tag = "setting_playlist_sections")
        }
        Part("ap_home") {
        ToggleRow(t("Continue watching on the TV's home screen"), settings.homeWatchNext, { update { it.copy(homeWatchNext = !it.homeWatchNext) } }, tag = "setting_home_watch_next", caption = t("Films and episodes you haven't finished appear in the home screen's Watch Next row (Android TV, not Fire TV)."))
        }
        Part("ap_favonly") {
        ToggleRow(t("Show Favorites only"), settings.favoritesOnly, { update { it.copy(favoritesOnly = !it.favoritesOnly) } }, tag = "setting_favorites_only", caption = t("The groups list offers only your favorites, and every playlist opens on them."))
        // Hide, show and order the playlist's groups (also in a channel's menu): where people coming from other players look.
        settings.activePlaylistId?.let { pid ->
            val nav = LocalNavigator.current
            NavRow(t("Manage groups"), { nav.push(Screen.ManageGroups(pid)) }, tag = "setting_manage_groups")
        }
        }
        Part("ap_guide") {
        Heading(t("TV guide"))
        ToggleRow(t("TV guide over the full-screen video"), settings.guideOverlay, { update { it.copy(guideOverlay = !it.guideOverlay) } }, tag = "setting_guide_overlay")
        if (!settings.guideOverlay) ToggleRow(t("Smaller video preview in the TV guide"), settings.guideSmallPreview, { update { it.copy(guideSmallPreview = !it.guideSmallPreview) } }, tag = "setting_guide_small_preview")
        ToggleRow(t("Two-line programme titles in the guide"), settings.twoLineTitles, { update { it.copy(twoLineTitles = !it.twoLineTitles) } }, tag = "setting_two_line_titles")
        ToggleRow(
            t("Colour shows by genre"), settings.genreColours, { update { it.copy(genreColours = !it.genreColours) } }, tag = "setting_genre_colours",
            caption = t("Movies purple, series pink, sports orange, news blue, kids yellow, documentaries teal. Not every guide says the genre."),
        )
        ValueRow(t("Highlight in the TV guide"), settings.guideHighlight.label, "setting_guide_highlight") {
            update { it.copy(guideHighlight = GuideHighlight.entries.after(it.guideHighlight)) }
        }
        // Sedate TV: how many hours the TV guide shows across the screen; fewer make the programmes wider.
        ValueRow(t("Time across the TV guide"), tf("%s hours", app.tiviate.ui.guide.spanHours((app.tiviate.ui.guide.tvGuideWindowMs(settings.tvGuideMinutes) / 60_000L).toInt())), "setting_tv_guide_span") {
            update { it.copy(tvGuideMinutes = app.tiviate.ui.guide.nextTvGuideSpan(it.tvGuideMinutes)) }
        }
        }
        Part("ap_screens") {
        Heading(t("Screens"))
        ToggleRow(t("Channel list with a small video window"), settings.listPreview, { update { it.copy(listPreview = !it.listPreview) } }, tag = "setting_list_preview")
        ToggleRow(t("Stay on the channel list after switching"), settings.stayOnList, { update { it.copy(stayOnList = !it.stayOnList) } }, tag = "setting_stay_on_list")
        ValueRow(t("Play the channel you stop on in the list"), if (settings.autoplayDelaySec == 0) t("Off") else "after ${settings.autoplayDelaySec} s", "setting_autoplay") {
            update { it.copy(autoplayDelaySec = listOf(0, 1, 2, 3).after(it.autoplayDelaySec)) }
        }
        ToggleRow(t("Show what's on in the channel list"), settings.listShowProgramme, { update { it.copy(listShowProgramme = !it.listShowProgramme) } }, tag = "setting_list_programme")
        ToggleRow(t("Show programme descriptions"), settings.listShowDescription, { update { it.copy(listShowDescription = !it.listShowDescription) } }, tag = "setting_list_description")
        if (LocalFormFactor.current == FormFactor.TV) {
            ToggleRow(t("The channel's programmes beside the list"), settings.programmesBesideList, { update { it.copy(programmesBesideList = !it.programmesBesideList) } }, tag = "setting_programmes_beside_list", caption = t("Right goes to them: OK plays an aired one from the archive, the one on now, or sets a reminder for a later one."))
        }
        ValueRow(
            t("Close the channel list and options after"),
            app.tiviate.data.PanelTimeout.shown(settings.panelTimeoutSec, BuildConfig.SEDATE).let { if (it == 0) t("Never") else "$it s" },
            "setting_panel_timeout",
        ) { update { it.copy(panelTimeoutSec = app.tiviate.data.PanelTimeout.next(it.panelTimeoutSec, BuildConfig.SEDATE)) } }
        }
        Part("ap_search") {
        Heading(t("Search"))
        ToggleRow(t("Favorites first in search"), settings.searchFavoritesFirst, { update { it.copy(searchFavoritesFirst = !it.searchFavoritesFirst) } }, tag = "setting_search_favorites_first")
        ToggleRow(t("Remember recent searches"), settings.searchHistoryOn, {
            update { it.copy(searchHistoryOn = !it.searchHistoryOn, recentSearches = if (it.searchHistoryOn) emptyList() else it.recentSearches) }
        }, tag = "setting_search_history")
        ToggleRow(t("Movies and series in search"), settings.searchLibrary, { update { it.copy(searchLibrary = !it.searchLibrary) } }, tag = "setting_search_library")
        ToggleRow(t("Remember watched programmes"), settings.programmeHistoryOn, {
            update { it.copy(programmeHistoryOn = !it.programmeHistoryOn, programmeHistory = if (it.programmeHistoryOn) emptyList() else it.programmeHistory) }
        }, tag = "setting_programme_history", caption = t("Search shows the programmes you watched lately; OK plays one again from catch-up when the channel has it."))
        }
        Part("ap_info_h") {
        Heading(ts("Info bar", "heading"))
        }
        Part("ap_info") {
        ToggleRow(t("Show video and sound details"), settings.showStreamBadges, { update { it.copy(showStreamBadges = !it.showStreamBadges) } }, tag = "setting_stream_badges", caption = t("The resolution, frame rate and sound format beside the channel's name."))
        ToggleRow(t("Show playlist and group name in the info bar"), settings.showPlaylistAndGroup, { update { it.copy(showPlaylistAndGroup = !it.showPlaylistAndGroup) } }, tag = "setting_show_source")
        val seconds = settings.bannerTimeoutMs / 1000
        ValueRow(t("Info bar stays for"), "$seconds s", "setting_banner_timeout") { update { it.copy(bannerTimeoutMs = nextBanner(it.bannerTimeoutMs)) } }
        ToggleRow(t("Show clock"), settings.showClock, { update { it.copy(showClock = !it.showClock) } })
        Folded(t("Clock"), "setting_clock_group") {
            ValueRow(t("Clock size"), settings.clockSize.label, "setting_clock_size") { update { it.copy(clockSize = app.tiviate.data.ClockSize.entries.after(it.clockSize)) } }
            ToggleRow(t("Show the date"), settings.clockShowDate, { update { it.copy(clockShowDate = !it.clockShowDate) } }, tag = "setting_clock_date")
            ValueRow(t("Clock on the video"), settings.clockCorner.label, "setting_clock_corner") { update { it.copy(clockCorner = app.tiviate.data.ClockCorner.entries.after(it.clockCorner)) } }
        }
        }
        Part("ap_icon") {
        // The Play build has its own single icon (TVphile's), as has Sedate TV; the picker's choices are Tiviate's.
        if (!BuildConfig.PLAY && !BuildConfig.SEDATE) {
            // Discussion #83: set once, so folded away.
            Folded(t("App icon"), "setting_app_icon_group") { AppIconPicker() }
        }
        }
    }
}

private fun nextBanner(ms: Int): Int = listOf(3_000, 4_000, 6_000, 8_000).let { list -> list[(list.indexOf(ms).coerceAtLeast(0) + 1) % list.size] }

@Composable
internal fun OtherSection() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var done by remember { mutableStateOf(false) }
    SectionColumn {
        Part("o_backup") {
        BackupRows()
        }
        Part("o_recent") {
        Heading(t("Recent channels"))
        ValueRow(t("Channels to keep"), "${settings.recentCount}", "setting_recent_count") {
            scope.launch { graph.settings.update { it.copy(recentCount = listOf(20, 50, 100).after(it.recentCount)) } }
        }
        ValueRow(t("Add a channel after watching for"), "${settings.recentDelaySec} s", "setting_recent_delay") {
            scope.launch { graph.settings.update { it.copy(recentDelaySec = listOf(3, 5, 10, 30).after(it.recentDelaySec)) } }
        }
        // Sedate TV (round 6): Clear history asks first, with the focus on Cancel.
        var confirmClear by remember { mutableStateOf(false) }
        NavRow(if (done) ts("History cleared", "settings_recent") else ts("Clear history", "settings_recent"), { if (!done) confirmClear = true }, tag = "clear_history", destructive = true)
        if (confirmClear) ConfirmQuestion(
            t("Clear the Channel History?"), t("The list of recently watched channels for this playlist is emptied."), t("Clear"), "clear_history_question",
            onConfirm = { confirmClear = false; settings.activePlaylistId?.let { pid -> scope.launch { graph.playlists.clearHistory(pid); done = true } } },
            onCancel = { confirmClear = false },
        )
        }
    }
}

@Composable
internal fun AboutSection() {
    var reporting by remember { mutableStateOf(false) }
    SectionColumn {
        Part("ab_hero") {
        AboutHero()
        }
        if (BuildConfig.SELF_UPDATE) {
            Part("ab_updates_h") {
            Heading(t("Updates"))
            }
            Part("ab_updates") {
            UpdateRows()
            }
        }
        Part("ab_help") {
        SectionOnlyHeading(t("Help and feedback"))
        val context = androidx.compose.ui.platform.LocalContext.current
        val scope = rememberCoroutineScope()
        var logNote by remember { mutableStateOf<String?>(null) }
        NavRow(
            t("Send logs"), { scope.launch { if (!app.tiviate.data.Logs.share(context)) logNote = t("No app on this device can receive the log.") } }, tag = "about_send_logs",
            caption = logNote ?: t("Shares Tiviate's recent log as a text file for a bug report. Links are cut down to their server name and logins are taken out."),
            inlineCaption = logNote != null,
        )
        // Owner (4 Dec 2026): a report straight to the developer, also from a TV with no app to share to (GitHub #31).
        if (app.tiviate.data.Reports.available) {
            val graph = LocalGraph.current
            val settings by graph.settings.screenSettings.collectAsStateWithLifecycle(graph.settings.latest)
            NavRow(
                t("Send a report to the developer"), { reporting = true }, tag = "about_send_report",
                caption = t("Sends what Tiviate did lately (what played, errors), the Tiviate version and the device model to the developer. Logins and links are taken out."),
            )
            ToggleRow(
                t("Send crash and problem reports automatically"), settings.autoCrashReports,
                { scope.launch { graph.settings.update { it.copy(autoCrashReports = !it.autoCrashReports) } } }, tag = "setting_auto_crash_reports",
            )
        }
        // Google Play builds: no donation links in the app (Play's payments policy), and the privacy policy linked.
        }
        Part("ab_support") {
        if (!BuildConfig.PLAY) SupportRows() else PrivacyRow()
        }
        Part("ab_legal") {
        Heading(t("Legal"))
        Column(Modifier.fillMaxWidth().reachableByRemote().infoPanel().padding(horizontal = if (Tokens.minimal) Tokens.RowPadH else 20.dp, vertical = if (Tokens.minimal) 12.dp else 18.dp).testTag("about_legal"), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
            LegalText(t("Tiviate is a player only. It does not provide, host or store any channels, playlists or streams."))
            LegalText(t("You add your own subscription from your own provider, and you are responsible for having the right to watch it."))
            // Not in the Play build: naming another app there invites a trademark flag, and the lines above already say it.
            if (!BuildConfig.PLAY) LegalText(t("Tiviate is an independent project. It is not affiliated with TiviMate or any IPTV provider, and contains none of their code, images or text."))
            // Sedate TV: accounts and sync exist there, so its line says what PRIVACY.md says (wording approved by Robert).
            LegalText(if (BuildConfig.SEDATE) t("An account is not required. Your playlists, logins and settings stay on this device unless you turn on sync or export a backup.") else t("No accounts, no ads and no tracking: your logins stay on this device."))
            Text(t("Licence: GNU GPL v3.0"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.Medium))
            LegalText(
                t("Open-source components: AndroidX Media3 (ExoPlayer), Jetpack Compose & Compose for TV, Room, WorkManager, ") +
                    t("DataStore, Paging (Apache-2.0); OkHttp & Okio, Moshi (Apache-2.0); Coil (Apache-2.0); XZ for Java (0BSD); Kotlin (Apache-2.0); ") +
                    t("Jellyfin FFmpeg decoder and FFmpeg (GPL-3.0)."),
            )
        }
        }
    }
    // Outside the scrolling column, like the other sections' dialogs: inside it a phone's sheet had no height to fill.
    if (reporting) SettingsOverlay { ReportDialog { reporting = false } }
}

private val AboutPanel = RoundedCornerShape(24.dp)

/**
 * A panel with nothing to press (QR codes, the legal text) that the remote can still reach: Down moves onto it, so the
 * page scrolls to it; a ring shows it is there. Without it, focus stopped at the last button and the rest stayed hidden.
 */
@Composable
private fun Modifier.reachableByRemote(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .focusable()
        // Minimalist: the rows' focused fill under the ring too.
        .then(if (focused && Tokens.minimal) Modifier.background(Tokens.Focused, Tokens.Shape) else Modifier)
        .then(if (focused) Modifier.border(Tokens.FocusBorder, Tokens.Cyan, if (Tokens.minimal) Tokens.Shape else AboutPanel) else Modifier)
}

@Composable
private fun LegalText(text: String) = Text(text, style = TextStyle(color = Tokens.TextSecondary, fontSize = 13.sp, lineHeight = 19.sp))

/** About's header (design A): the app with its version and what it is, then who made it. */
@Composable
private fun AboutHero() {
    // Minimalist: no panel, a smaller logo and name, the version as plain accent text and a plain round avatar.
    val minimal = Tokens.minimal
    Column(Modifier.fillMaxWidth().then(if (minimal) Modifier.padding(horizontal = Tokens.RowPadH, vertical = 8.dp) else Modifier.background(Tokens.Surface, AboutPanel).padding(20.dp)), verticalArrangement = Arrangement.spacedBy(if (minimal) 12.dp else 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // The logo layer of the adaptive icon (as on the welcome screen); the Play build's resources give TVphile's.
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(app.tiviate.R.mipmap.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(if (minimal) 60.dp else 84.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(app.tiviate.APP_NAME, style = if (minimal) TextStyle(color = Tokens.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.Text, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp))
                    Text(
                        BuildConfig.VERSION_NAME,
                        if (minimal) Modifier else Modifier.background(Tokens.Cyan.copy(alpha = 0.16f).compositeOver(Tokens.Surface), Tokens.PillShape).padding(horizontal = 12.dp, vertical = 4.dp),
                        style = TextStyle(color = Tokens.Cyan, fontSize = 14.sp, fontWeight = if (minimal) FontWeight.SemiBold else FontWeight.Bold),
                    )
                }
                Text(t("A player for your own IPTV playlists. Tiviate doesn't provide any channels or content."), style = TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, lineHeight = 20.sp))
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(if (minimal) Tokens.Outline else Tokens.Background))
        // Who made it.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(if (minimal) 40.dp else 48.dp).then(if (minimal) Modifier.background(Tokens.Raised, CircleShape) else Modifier.background(Tokens.BrandGradient, CircleShape)), contentAlignment = Alignment.Center) {
                Text("AK", style = TextStyle(color = Tokens.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold))
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(tf(if (BuildConfig.SEDATE) app.tiviate.SedateText.CREDIT else "Made by %s", AUTHOR_NAME), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                Text(if (BuildConfig.SEDATE) app.tiviate.SedateText.ORIGINAL_URL else "github.com/$AUTHOR_GITHUB", style = TextStyle(color = Tokens.Cyan, fontSize = 14.sp, fontWeight = FontWeight.Medium))
                // Google Play builds update only through Play.
                Text(
                    if (BuildConfig.PLAY) tf("Source code: %s", PROJECT_URL) else tf("Source code and updates: %s", PROJECT_URL),
                    style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize),
                )
            }
        }
    }
}

/**
 * Support Tiviate: QR codes for the maker's PayPal page and UPI ID on TVs (Fire TV has no browser); on phones, buttons
 * that open PayPal and the phone's UPI app.
 */
@Composable
private fun SupportRows() {
    val context = androidx.compose.ui.platform.LocalContext.current
    fun open(uri: String) = runCatching {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    Heading(t(if (BuildConfig.SEDATE) app.tiviate.SedateText.SUPPORT else "Support Tiviate"))
    Caption(if (BuildConfig.SEDATE) tf(app.tiviate.SedateText.SUPPORT_CAPTION, AUTHOR_NAME) else t("Tiviate is free. If you like it, you can support it with PayPal or UPI."))
    if (LocalFormFactor.current == FormFactor.TV) {
        Row(Modifier.fillMaxWidth().reachableByRemote().infoPanel().padding(if (Tokens.minimal) Tokens.RowPadH else 20.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            for ((label, uri, shown, tag) in listOf(
                listOf("PayPal", DONATE_URL, DONATE_URL.removePrefix("https://"), "support_paypal"),
                listOf("UPI", UPI_URI, UPI_ID, "support_upi"),
            )) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    app.tiviate.ui.components.QrImage(uri, 120.dp, Modifier.testTag(tag))
                    Text(label, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                    Text(shown, style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
                }
            }
        }
    } else {
        NavRow(t("Donate with PayPal"), { open(DONATE_URL) }, tag = "support_paypal_open", caption = DONATE_URL.removePrefix("https://"))
        NavRow(t("Pay with UPI"), { open(UPI_URI) }, tag = "support_upi_open", caption = "UPI: $UPI_ID")
    }
}

const val DONATE_URL = "https://paypal.me/amitoo7"
const val UPI_ID = "amitk2108@ptyes"
/** A UPI payment link any UPI app opens (or scans as a QR code): the amount is the payer's to choose. */
const val UPI_URI = "upi://pay?pa=$UPI_ID&pn=Amit%20Kumar&cu=INR"

/** The maker of Tiviate, shown in Settings → About (and in the README). */
const val AUTHOR_NAME = "Amit Kumar"
const val AUTHOR_GITHUB = "Amitk2108"
val PROJECT_URL = if (BuildConfig.SEDATE) app.tiviate.SedateText.SOURCE_URL else "github.com/Amitk2108/tiviate"

/** Google Play wants the privacy policy reachable in the app: a QR code on TVs (Fire TV has no browser), a button on phones. */
@Composable
private fun PrivacyRow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    if (LocalFormFactor.current == FormFactor.TV) {
        Row(Modifier.fillMaxWidth().reachableByRemote().infoPanel().padding(if (Tokens.minimal) Tokens.RowPadH else 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            app.tiviate.ui.components.QrImage(PRIVACY_URL, 96.dp, Modifier.testTag("about_privacy"))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(t("Privacy policy"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
                Text(PRIVACY_URL.removePrefix("https://"), style = TextStyle(color = Tokens.Cyan, fontSize = Tokens.CaptionSize, fontWeight = FontWeight.Medium))
            }
        }
    } else {
        NavRow(t("Privacy policy"), {
            runCatching {
                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(PRIVACY_URL)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }, tag = "about_privacy_open", caption = PRIVACY_URL.removePrefix("https://"))
    }
}

const val PRIVACY_URL = "https://amitk2108.github.io/tiviate/tvphile/privacy.html"


@Composable
private fun UpdateRows() {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    NavRow(if (checking) t("Updating…") else t("Check for updates"), {
            if (checking) return@NavRow
            checking = true
            result = null
            scope.launch {
                val latest = app.tiviate.data.update.UpdateChecker.latest(graph.http, settings.testBuilds)
                checking = false
                result = when {
                    latest == null -> t("Couldn't check for updates")
                    app.tiviate.data.update.UpdateChecker.isNewer(latest.version, BuildConfig.VERSION_NAME, settings.testBuilds) -> { app.tiviate.ui.components.UpdatePrompt.release = latest; null }
                    else -> t("You have the latest version")
                }
            }
        }, tag = "about_check_updates", caption = result,
        // The result ("You have the latest version") is information: it stays under the name in Minimalist too, as logNote does.
        inlineCaption = result != null)
    ToggleRow(t("Check for updates automatically"), settings.checkUpdates, { scope.launch { graph.settings.update { it.copy(checkUpdates = !it.checkUpdates) } } }, tag = "setting_check_updates")
    if (settings.checkUpdates) AutoUpdateRow(settings.autoInstallUpdates) // Sedate: quiet updates
    ToggleRow(t("Test builds"), settings.testBuilds, { scope.launch { graph.settings.update { it.copy(testBuilds = !it.testBuilds) } } }, tag = "setting_test_builds", caption = t("Early versions with the newest fixes, before the release. They can have new bugs; the next release replaces them."))
}

/**
 * Restores the backup at [uri] (its playlists' channels load first), then restarts the screens; [done] says whether it
 * worked. The guides and Movies & Series load afterwards in the background: waiting for a big guide kept the dialog up
 * for many minutes (GitHub #45).
 */
internal fun restoreBackup(graph: app.tiviate.AppGraph, activity: android.app.Activity, uri: android.net.Uri, done: (Boolean) -> Unit) {
    graph.appScope.launch {
        val ok = runCatching {
            val json = app.tiviate.data.backup.BackupFiles.read(activity, uri)
            restoreJson(graph, json)
        }.isSuccess
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            done(ok)
            if (ok) activity.recreate()
        }
    }
}

/** A backup's data, settings and channels; then the guides and films in the background. */
internal suspend fun restoreJson(graph: app.tiviate.AppGraph, json: String) {
    graph.player.stop()
    app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME, graph.channelChoices).restore(json) { id -> graph.playlists.syncChannels(id) }
    // The backup's reminders are only settings so far: schedule them.
    app.tiviate.data.Reminders.reschedule(graph.appContext, graph.settings.settings.first())
    graph.playlists.loadGuidesAndLibraries()
}

/** A backup file opened from a file manager: restore it, or not. */
@Composable
internal fun RestoreBackupDialog(uri: android.net.Uri, onClose: () -> Unit) {
    val graph = LocalGraph.current
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    // Back closes it, also while restoring (that goes on, and the screens restart when it's done): on a TV the dialog
    // had no way out (GitHub #45).
    androidx.activity.compose.BackHandler { onClose() }
    app.tiviate.ui.organise.DialogFrame(t("Restore this backup?"), "restore_backup_dialog", onDismiss = { onClose() }) {
        Caption(
            when {
                failed -> ts("Couldn't read this backup", "restore_dialog")
                busy -> t("Restoring… loading your channels")
                else -> t("It replaces the playlists, favourites and settings on this TV.")
            },
        )
        if (!busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
                ActionButton(t("Restore"), {
                    val a = activity ?: return@ActionButton
                    busy = true
                    restoreBackup(graph, a, uri) { ok -> busy = false; if (ok) onClose() else failed = true }
                }, primary = true, tag = "restore_backup_confirm")
                ActionButton(t("Cancel"), onClose, Modifier.focusRequester(first), tag = "restore_backup_cancel") // Sedate TV (round 6): the safe choice first
            }
        }
    }
}

/** "Send a report to the developer": what happened, in the viewer's words, then Send. */
@Composable
private fun ReportDialog(onClose: () -> Unit) {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var note by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    androidx.activity.compose.BackHandler { onClose() }
    app.tiviate.ui.organise.DialogFrame(t("Send a report to the developer"), "report_dialog", onDismiss = { onClose() }) {
        if (!sent) {
            TvTextField(t("What happened? (you can leave it empty)"), note, { note = it }, Modifier.fillMaxWidth().focusRequester(first), tag = "report_note", keyboardType = androidx.compose.ui.text.input.KeyboardType.Text)
            // The owner (7 Dec 2026): reports came in anonymous and couldn't be answered. Only if the viewer fills it in.
            TvTextField(t("How can I reach you? (optional: an email, or a Reddit or GitHub name)"), contact, { contact = it }, Modifier.fillMaxWidth(), tag = "report_contact", keyboardType = androidx.compose.ui.text.input.KeyboardType.Email)
        }
        Caption(status ?: t("Sends what Tiviate did lately (what played, errors), the Tiviate version and the device model to the developer. Logins and links are taken out."))
        Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
            if (!sent) ActionButton(if (busy) t("Sending…") else t("Send"), {
                if (busy) return@ActionButton
                busy = true
                graph.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                    status = runCatching { app.tiviate.data.Reports.send(context, graph.http, "report", if (contact.isBlank()) note else listOf(note.trim(), "Contact: ${contact.trim()}").filter { it.isNotEmpty() }.joinToString("\n\n")) }.fold(
                        { n -> sent = true; tf("Sent, report number %d. Mention it when you write about the problem.", n) },
                        { e -> tf("Couldn't send the report: %s", e.message ?: "") },
                    )
                    busy = false
                }
            }, primary = true, tag = "report_send")
            ActionButton(if (sent) t("Close") else t("Cancel"), onClose, tag = "report_close")
        }
    }
}

@Composable
internal fun BackupRows() {
    val graph = LocalGraph.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = context as? android.app.Activity
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var backups by remember { mutableStateOf(emptyList<app.tiviate.data.backup.BackupFile>()) }
    var confirm by remember { mutableStateOf<android.net.Uri?>(null) }
    val backup = remember { app.tiviate.data.backup.Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME) }
    LaunchedEffect(Unit) { backups = app.tiviate.data.backup.BackupFiles.list(context) }

    fun restore(uri: android.net.Uri) {
        busy = true
        status = t("Restoring… loading your channels")
        restoreBackup(graph, activity ?: return, uri) { ok -> busy = false; if (!ok) status = t("Couldn't read this backup") }
    }
    val writePermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }

    Part("bk_h") {
    Heading(t("Backup"))
    }
    Caption(t("Backups include your playlist logins — keep the file private."))
    // Design A: one panel of rows (back up, restore from a file, each saved backup, move), not a line of buttons.
    NavRow(t("Back up now"), {
            if (busy) return@NavRow
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q &&
                androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) { writePermission.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE); return@NavRow }
            scope.launch {
                // A save that fails says so, with the reason (it said "Couldn't read this backup", Reddit), and logs it.
                status = runCatching {
                    val where = app.tiviate.data.backup.BackupFiles.save(context, backup.toJson())
                    tf("Saved to %s", where) + if (where.startsWith("Android/data/")) " " +
                        t("This TV doesn't let apps save in Download, so it's in Tiviate's own folder, which goes if Tiviate is uninstalled: copy it elsewhere to keep it.") else ""
                }
                    .getOrElse { e ->
                        app.tiviate.data.EventLog.note("Backup", "save failed: $e")
                        tf("Couldn't save the backup: %s", e.message ?: e.javaClass.simpleName)
                    }
                backups = app.tiviate.data.backup.BackupFiles.list(context)
            }
        }, tag = "backup_now")
    // Report #158 and Reddit (Fire TV): no system file picker, so the in-app chooser (Sedate reddit-fixes, B3).
    val nav = app.tiviate.ui.LocalNavigator.current
    NavRow(t("Restore a backup"), { nav.push(app.tiviate.ui.Screen.RestoreBackup) }, tag = "backup_pick", caption = t("From this device, a USB drive or your phone"))
    backups.take(5).forEach { f ->
        NavRow(t("Restore") + ": " + f.name.substringAfter("-backup-").removeSuffix(".json"), { confirm = f.uri }, tag = "backup_restore_${f.name}")
    }
    // Moving to the renamed app on Google Play (owner, 8 Dec 2026): the whole backup handed straight to it.
    app.tiviate.data.backup.AppMove.newPackage?.let { pkg ->
        val name = app.tiviate.data.backup.AppMove.newName ?: pkg
        NavRow(tf("Move everything to %s", name), {
            if (busy) return@NavRow
            scope.launch {
                val sent = runCatching { app.tiviate.data.backup.AppMove.send(context, backup.toJson(), pkg) }.getOrDefault(false)
                if (!sent) status = tf("Install %s from Google Play, then try again.", name)
            }
        }, tag = "backup_move", caption = tf("Sends your playlists, favourites, channel changes, film progress and settings straight to %s. Recordings stay here.", name))
    }
    status?.let { Caption(it) }
    confirm?.let { uri ->
        Column(Modifier.fillMaxWidth().background(Tokens.Surface, if (Tokens.minimal) Tokens.Shape else RoundedCornerShape(24.dp)).padding(if (Tokens.minimal) 16.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) Tokens.Gap else 12.dp)) {
            Text(t("Restore this backup?"), style = TextStyle(color = Tokens.Text, fontSize = if (Tokens.minimal) Tokens.HeadingSize else 18.sp, fontWeight = if (Tokens.minimal) FontWeight.SemiBold else FontWeight.Bold))
            Caption(t("It replaces the playlists, favourites and settings on this TV."))
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 10.dp)) {
                ActionButton(t("Restore"), { confirm = null; restore(uri) }, primary = true, tag = "backup_confirm")
                // One of the backups listed here (not a file picked elsewhere): it can be deleted too (Reddit).
                if (backups.any { it.uri == uri }) ActionButton(t("Delete"), {
                    confirm = null
                    scope.launch {
                        status = if (app.tiviate.data.backup.BackupFiles.delete(context, uri)) t("Backup deleted")
                            else t("Couldn't delete this backup. Delete it with a file manager.")
                        backups = app.tiviate.data.backup.BackupFiles.list(context)
                    }
                }, tag = "backup_delete", icon = androidx.compose.material.icons.Icons.Rounded.Delete)
                ActionButton(t("Cancel"), { confirm = null }, tag = "backup_cancel")
            }
        }
    }
}
