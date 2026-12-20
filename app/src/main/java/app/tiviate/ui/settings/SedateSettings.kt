package app.tiviate.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.tiviate.BuildConfig
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.t
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.ts

/**
 * Sedate TV's Settings: eight categories, each one page of subsections, put together from the rows of the original
 * sections (SettingsScreen.kt). Every row keeps its own code, setting, tag and conditions; only where it is shown
 * changes. Other builds never come here and keep their sections as they are.
 *
 * How: a section's rows are marked with [Part]. Shown as itself (no [LocalParts]) a section draws every row, as
 * before; a category's page asks a section for some parts only and draws them in its own column.
 */

/** Sedate TV's categories, in order (the entries the original sections share keep their tags). */
internal val SEDATE_SECTIONS: List<Section> = listOf(
    Section.PLAYLISTS, Section.CHANNELS, Section.PLAYER, Section.REMOTE,
    Section.RECORDING, Section.PARENTAL, Section.ACCOUNT_SYNC, Section.ABOUT,
)

/** Help lines that are Sedate TV's own (no other build shows them; English until they are translated). */
internal object SedateCopy {
    const val KEEP_WATCHING_HELP = "The current channel continues playing while Settings is open."
    const val CATCHUP_GUESS_HELP = "Attempts to play past programs on channels not marked as supporting catch-up."
    const val CATCHUP_GROUP_HELP = "Shows channels with catch-up in one group."
    const val SYNC_DETAIL = "Favorites are merged. If the same setting changes on both devices, the value synced first is kept. If playlists change on both devices, select the playlist setup to keep."
    const val PHONE_PLAYLIST = "Scan the QR code to enter playlist details on your phone."
    const val PHONE_KEYS = "Scan the QR code to enter API keys on your phone."
    const val PHONE_SERVER = "Scan the QR code to enter the server address on your phone."
    const val PHONE_ORGANISE = "Scan the QR code to edit channels and groups on your phone."
    const val PHONE_RESTORE = "Scan the QR code to send a backup file from your phone."

    /** The line under "Enter details on your phone" for [form]; none where the panel serves no single purpose. */
    fun phoneHelp(form: app.tiviate.data.PhoneLink.Form): String? = when (form) {
        app.tiviate.data.PhoneLink.Form.PLAYLIST -> PHONE_PLAYLIST
        app.tiviate.data.PhoneLink.Form.KEYS -> PHONE_KEYS
        app.tiviate.data.PhoneLink.Form.SERVER -> PHONE_SERVER
        app.tiviate.data.PhoneLink.Form.ORGANISE -> PHONE_ORGANISE
        app.tiviate.data.PhoneLink.Form.SYNC -> null
    }
}

/** The parts of a section to draw; null (every build but Sedate TV's pages) draws the whole section. */
internal val LocalParts = compositionLocalOf<Set<String>?> { null }

/** True inside a [SectionColumn]: a section drawn there adds its rows to it instead of scrolling on its own. */
internal val LocalInSectionColumn = compositionLocalOf { false }

/** Rows of a section that a Sedate TV page can ask for by [id]. */
@Composable
internal fun Part(id: String, content: @Composable () -> Unit) {
    val parts = LocalParts.current
    if (parts == null || id in parts) content()
}

/** Rows drawn only when a Sedate TV page asks for [id] (never in the section shown as itself). */
@Composable
internal fun OnlyInPart(id: String, content: @Composable () -> Unit) {
    val parts = LocalParts.current
    if (parts != null && id in parts) content()
}

/** Where a page draws its sections' dialogs: outside the scrolling column, which gives a dialog no height. */
internal class OverlayHost { val items = mutableStateMapOf<Any, @Composable () -> Unit>() }

internal val LocalOverlayHost = compositionLocalOf<OverlayHost?> { null }

/** A section's dialog. In a Sedate TV page it is handed to the page's [OverlayHost]; elsewhere it is drawn in place. */
@Composable
internal fun SettingsOverlay(content: @Composable () -> Unit) {
    val host = LocalOverlayHost.current
    if (host == null) { content(); return }
    val key = remember { Any() }
    val current by rememberUpdatedState(content)
    DisposableEffect(host) {
        host.items[key] = { current() }
        onDispose { host.items.remove(key) }
    }
}

/** The page open inside a category (API Keys under Playback), and the row the focus returns to. */
internal object SedateNav {
    const val API_KEYS = "api_keys"
    var page by mutableStateOf<String?>(null)
    fun close() { page = null }
}

/** Settings opens on Playback with API Keys showing (the films' "free TMDB key" hint). */
internal fun sedateOpenApiKeys(): Section {
    SedateNav.page = SedateNav.API_KEYS
    return Section.PLAYER
}

/** The title over the right-hand pane when a page is open inside [section]; null for the category itself. */
@Composable
internal fun sedatePageTitle(section: Section): String? =
    if (BuildConfig.SEDATE && section == Section.PLAYER && SedateNav.page == SedateNav.API_KEYS) ts("API keys", "nav") else null

/** Playback, Advanced: the row that opens the API Keys page. */
@Composable
internal fun SedateApiKeysRow() {
    NavRow(ts("API keys", "nav"), { SettingsMemory.openedFrom = "sedate_api_keys"; SedateNav.page = SedateNav.API_KEYS }, tag = "setting_api_keys", modifier = pageRow("sedate_api_keys"))
}

/** A subsection's name inside a category's page. */
@Composable
internal fun SubTitle(text: String, tag: String) {
    val minimal = Tokens.minimal
    Text(
        text,
        Modifier.padding(start = if (minimal) Tokens.RowPadH else 4.dp, top = if (minimal) 18.dp else 22.dp, bottom = 2.dp).semantics { heading() }.testTag("subsection_$tag"),
        style = TextStyle(color = Tokens.Cyan, fontSize = if (minimal) 16.sp else 19.sp, fontWeight = FontWeight.Bold),
    )
}

/**
 * A heading inside a section that Sedate TV's page already names with a sub-heading of its own (Playlist Updates over
 * "Updates", Back Button over "Back"): drawn only where the section is shown as itself (round 8).
 */
@Composable
internal fun SectionOnlyHeading(text: String) {
    if (LocalParts.current == null) Heading(text)
}

@Composable
private fun Parts(vararg ids: String, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalParts provides ids.toSet(), content = content)

/** No part asked for: a section then draws only the rows it has not marked. */
private const val REST = "-"

@Composable
internal fun SedateSectionContent(section: Section) {
    val host = remember { OverlayHost() }
    if (section == Section.PLAYER && SedateNav.page == SedateNav.API_KEYS) {
        // Back (or the section list) returns to Playback, on the row that opened this page.
        androidx.activity.compose.BackHandler { SedateNav.close() }
        ApiKeysSection()
        return
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalOverlayHost provides host) {
            SectionColumn {
                when (section) {
                    Section.PLAYLISTS -> PlaylistsPage()
                    Section.CHANNELS -> ChannelsPage()
                    Section.PLAYER -> PlaybackPage()
                    Section.REMOTE -> RemotePage()
                    Section.RECORDING -> RecordingPage()
                    Section.PARENTAL -> ProfilesPage()
                    Section.ACCOUNT_SYNC -> AccountPage()
                    Section.ABOUT -> AppPage()
                    else -> Unit
                }
            }
        }
        host.items.values.forEach { it() }
    }
}

@Composable
private fun PlaylistsPage() {
    SubTitle(t("Manage Playlists"), "manage_playlists")
    Parts("p_manage", "p_open_on") { PlaylistsSection() }
    SubTitle(t("Playlist Updates"), "playlist_updates")
    Parts("p_updates") { PlaylistsSection() }
    SubTitle(t("Advanced"), "playlists_advanced")
    Parts("g_conn") { GeneralSection() }
}

@Composable
private fun ChannelsPage() {
    SubTitle(t("Channel List & Groups"), "channel_list")
    Parts("p_channels", "p_fav") { PlaylistsSection() }
    Parts("ap_channels", "ap_groups", "ap_favonly", "ap_screens") { AppearanceSection() }
    SubTitle(t("Guide Layout"), "guide_layout")
    Parts("tg_phone_min") { GuideSection() }
    Parts("ap_guide_font", "ap_guide") { AppearanceSection() }
    SubTitle(ts("TV guide sources", "subsection"), "guide_sources")
    Parts("p_guide") { PlaylistsSection() }
    Parts("tg_sources", "tg_upd_h", "tg_past", "tg_upd") { GuideSection() }
    SubTitle(t("Reminders"), "reminders")
    Parts("tg_rem_lead", "tg_rem") { GuideSection() }
    SubTitle(t("Search & History"), "search_history")
    Parts("ap_search") { AppearanceSection() }
    Parts("o_recent") { OtherSection() }
    SubTitle(t("Sports"), "sports")
    SportsSection()
}

@Composable
private fun PlaybackPage() {
    Parts("pb_more") { PlayerSection() }
    SubTitle(t("Picture and sound"), "picture_sound")
    Parts("ap_spinner") { AppearanceSection() }
    Parts("pb_top", "pb_pic", "pb_substyle", "pb_all") { PlayerSection() }
    SubTitle(t("Live TV and the archive"), "live_tv")
    Parts("g_play_in_settings") { GeneralSection() }
    Parts("pb_live", "pb_catchup_guess") { PlayerSection() }
    SubTitle(t("Films and series"), "movies_series")
    Parts("pb_film") { PlayerSection() }
    SubTitle(ts("Info bar", "heading"), "info_bar")
    Parts("ap_solid", "ap_info") { AppearanceSection() }
    // The mobile controls are the ones phones and tablets already have; a TV has none of them.
    if (LocalFormFactor.current != FormFactor.TV) {
        SubTitle(t("Mobile Playback"), "mobile_playback")
        Parts("pb_mobile") { PlayerSection() }
    }
    // "Advanced" is the folded group it always was, now with API Keys inside.
    Parts("pb_adv") { PlayerSection() }
}

@Composable
private fun RemotePage() {
    // Round 8: Remote Buttons and Player Controls each open a page of their own, and a sub-heading over either only
    // repeated its one row. The two rows lead the page, above the groups of settings.
    Parts("r_buttons") { RemoteSection() }
    Parts("r_cards") { RemoteSection() }
    SubTitle(t("Back Button"), "back_button")
    Parts("g_back") { GeneralSection() }
    SubTitle(t("Navigation"), "navigation")
    Parts("r_nav") { RemoteSection() }
}

@Composable
private fun RecordingPage() {
    Parts("rec_top", "rec_dl") { RecordingSection() }
    SubTitle(t("Storage"), "storage")
    Parts("rec_storage") { RecordingSection() }
    SubTitle(t("Timing"), "timing")
    Parts("rec_timing") { RecordingSection() }
    SubTitle(t("Automatic deletion"), "automatic_deletion")
    Parts("rec_autodel") { RecordingSection() }
}

@Composable
private fun ProfilesPage() {
    // Round 8: no sub-heading over the Profiles switch (it only repeated the switch's name).
    ProfilesSection()
    SubTitle(ts("Parental control", "subsection"), "parental_controls")
    ParentalSection()
}

@Composable
private fun AccountPage() {
    SubTitle(t("Account"), "account")
    Parts(REST) { AccountSection() }
    SubTitle(t("Sync"), "sync")
    SyncSection()
    SubTitle(t("Backup"), "backup")
    Parts("o_backup") { OtherSection() }
}

@Composable
private fun AppPage() {
    SubTitle(t("Appearance"), "appearance")
    Parts("ap_look", "ap_transp", "ap_anim", "ap_home", "ap_icon") { AppearanceSection() }
    // Round 8: the Language row needs no sub-heading of the same name.
    Parts("g_lang") { GeneralSection() }
    SubTitle(ts("When Tiviate starts", "heading"), "startup")
    Parts("g_start") { GeneralSection() }
    if (BuildConfig.SELF_UPDATE) {
        SubTitle(t("Updates"), "updates")
        Parts("ab_updates") { AboutSection() }
    }
    SubTitle(ts("Help and feedback", "subsection"), "help_diagnostics")
    Parts("ab_help") { AboutSection() }
    SubTitle(ts("About", "subsection"), "about")
    Parts("ab_hero", "ab_support", "ab_legal") { AboutSection() }
}
