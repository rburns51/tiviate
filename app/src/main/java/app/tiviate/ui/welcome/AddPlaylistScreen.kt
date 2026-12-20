package app.tiviate.ui.welcome

import app.tiviate.ui.minimalTouchTarget
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import app.tiviate.ui.components.verticalEdgeFade
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Stream
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import app.tiviate.core.stalker.StalkerUrls
import app.tiviate.data.stalker.StalkerBox
import app.tiviate.core.xtream.XtreamCredentials
import app.tiviate.data.db.PlaylistType
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.LocalNavigator
import app.tiviate.ui.Screen
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.components.ToggleRow
import app.tiviate.ui.components.TvTextField
import app.tiviate.ui.theme.Tokens
import app.tiviate.data.PhoneLink
import app.tiviate.ui.FormFactor
import app.tiviate.ui.LocalFormFactor
import app.tiviate.ui.components.PhonePanel
import java.io.File
import kotlinx.coroutines.launch
import app.tiviate.ui.t
import app.tiviate.ui.ts

@Composable
fun AddPlaylistScreen(initialType: PlaylistType, editId: Long? = null) {
    // The kind of playlist can change while this screen shows: the phone's page picks another and the form follows.
    var type by remember(initialType) { mutableStateOf(initialType) }
    var typeFromPhone by remember { mutableStateOf(0) }
    val graph = LocalGraph.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var epgUrl by remember { mutableStateOf("") }
    var userAgent by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var backups by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var serial by remember { mutableStateOf("") }
    var deviceId by remember { mutableStateOf("") }
    // GitHub #109: a Stalker portal's own login, when the provider gave one.
    var stalkerLogin by remember { mutableStateOf("") }
    var stalkerPassword by remember { mutableStateOf("") }
    var fileUri by remember { mutableStateOf<String?>(null) }
    var preferHls by remember { mutableStateOf(false) }
    var showBrowser by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    // Phones: the fields most people leave empty fold away under "Advanced" (open when editing one that uses them).
    var advancedOpen by remember { mutableStateOf(false) }
    val firstField = remember { FocusRequester() }
    // The phone picked another kind: the focused field may be gone, so the new form's first field takes the focus.
    LaunchedEffect(typeFromPhone) { if (typeFromPhone > 0) runCatching { firstField.requestFocus() } }
    val saveButton = remember { FocusRequester() }
    // Down from the last field always lands on "Add playlist" (never on Cancel).
    val toSave = Modifier.focusProperties { down = saveButton }

    // Editing: start from the saved details (the password field stays masked).
    LaunchedEffect(editId) {
        val p = editId?.let { graph.playlists.get(it) } ?: return@LaunchedEffect
        name = p.name
        epgUrl = p.epgUrl.orEmpty()
        userAgent = p.userAgent.orEmpty()
        server = p.xtreamServer.orEmpty()
        backups = p.xtreamBackupServers.orEmpty()
        username = p.xtreamUser.orEmpty()
        if (type == PlaylistType.STALKER) {
            StalkerBox.decode(p.xtreamPass).let { (sn, id) -> serial = sn; deviceId = id }
            StalkerBox.credentials(p.xtreamPass)?.let { (l, pw) -> stalkerLogin = l; stalkerPassword = pw }
        } else {
            password = p.xtreamPass.orEmpty()
        }
        preferHls = p.preferHls
        if (type == PlaylistType.M3U_FILE) fileUri = p.url else url = p.url.orEmpty()
        advancedOpen = listOf(epgUrl, userAgent, backups, serial, deviceId, stalkerLogin, stalkerPassword).any { it.isNotBlank() } || preferHls
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            fileUri = uri.toString()
        }
    }

    if (showBrowser) {
        FileBrowser(onPicked = { fileUri = it; showBrowser = false }, onCancel = { showBrowser = false })
        return
    }

    fun save() {
        error = validate(type, url, server, username, password, fileUri)
        if (error != null) return
        scope.launch {
            val repo = graph.playlists
            if (editId != null) {
                when (type) {
                    PlaylistType.M3U_URL -> repo.updateM3uUrl(editId, name, url, epgUrl, userAgent)
                    PlaylistType.M3U_FILE -> repo.updateM3uFile(editId, name, fileUri!!, epgUrl)
                    PlaylistType.XTREAM -> repo.updateXtream(editId, name, XtreamCredentials(server, username, password), preferHls, userAgent, backups)
                    PlaylistType.STALKER -> repo.updateStalker(editId, name, url, StalkerUrls.mac(username)!!, userAgent, StalkerBox.encode(serial, deviceId, stalkerLogin, stalkerPassword))
                }
                nav.push(Screen.Syncing(editId, isEdit = true)) // reload with the new details
                return@launch
            }
            val id = when (type) {
                PlaylistType.M3U_URL -> repo.addM3uUrl(name.ifBlank { defaultName(url) }, url, epgUrl, userAgent)
                PlaylistType.M3U_FILE -> repo.addM3uFile(name.ifBlank { t("Local playlist") }, fileUri!!, epgUrl)
                PlaylistType.XTREAM -> repo.addXtream(name.ifBlank { defaultName(server) }, XtreamCredentials(server, username, password), preferHls, userAgent, backups)
                PlaylistType.STALKER -> repo.addStalker(name.ifBlank { defaultName(url) }, url, StalkerUrls.mac(username)!!, userAgent, StalkerBox.encode(serial, deviceId, stalkerLogin, stalkerPassword))
            }
            nav.push(Screen.Syncing(id))
        }
    }

    // Sent from the phone ("Easier with your phone"): added at once and loaded, like Add playlist here.
    suspend fun fromPhone(f: Map<String, String>) {
        val repo = graph.playlists
        val given = f["name"].orEmpty().trim()
        val id = when (f["type"]) {
            "xtream" -> {
                val s = f["server"].orEmpty().trim()
                val u = f["username"].orEmpty().trim()
                val p = f["password"].orEmpty()
                if (s.isBlank() || u.isBlank() || p.isBlank()) { error = t("Server, username and password are all required"); return }
                repo.addXtream(given.ifBlank { defaultName(s) }, XtreamCredentials(s, u, p), preferHls = false)
            }
            "m3u" -> {
                val link = f["url"].orEmpty().trim()
                if (!link.startsWith("http://") && !link.startsWith("https://")) { error = t("Enter an address starting with http:// or https://"); return }
                val guide = f["epg"].orEmpty().trim()
                if (guide.isNotEmpty() && !guide.startsWith("http://") && !guide.startsWith("https://")) { error = t("Enter an address starting with http:// or https://"); return }
                repo.addM3uUrl(given.ifBlank { defaultName(link) }, link, guide.ifEmpty { null }, null)
            }
            "file" -> {
                val text = f["m3u"].orEmpty()
                if (!text.contains("#EXTINF")) { error = t("That file isn't an M3U playlist."); return }
                val file = File(context.filesDir, "playlists/phone-${System.currentTimeMillis()}.m3u").apply { parentFile?.mkdirs(); writeText(text) }
                val guide = f["epg_file"].orEmpty().trim()
                if (guide.isNotEmpty() && !guide.startsWith("http://") && !guide.startsWith("https://")) { error = t("Enter an address starting with http:// or https://"); return }
                repo.addM3uFile(given.ifBlank { f["filename"]?.substringBeforeLast('.')?.ifBlank { null } ?: t("Local playlist") }, file.absolutePath, guide.ifEmpty { null })
            }
            // Reddit (ImmediateArm7686): a Stalker portal from the phone, as Add playlist takes it here.
            "stalker" -> {
                val portal = f["portal"].orEmpty().trim()
                if (portal.isBlank()) { error = t("Enter the portal address your provider gave you"); return }
                val mac = StalkerUrls.mac(f["mac"].orEmpty()) ?: run { error = t("Enter the MAC address, for example 00:1A:79:12:34:56"); return }
                repo.addStalker(given.ifBlank { defaultName(portal) }, portal, mac, box = StalkerBox.encode(f["sn"].orEmpty(), f["device_id"].orEmpty()))
            }
            else -> return
        }
        nav.push(Screen.Syncing(id))
    }
    val phoneHelp = editId == null && LocalFormFactor.current == FormFactor.TV

    // The page's name, as on the welcome screen's card for it: the same icon, a big title, a line on what to enter.
    val header = @Composable { compact: Boolean ->
        Column(verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // Minimalist: the icon alone, no tonal badge behind it.
                if (Tokens.minimal) Icon(typeIcon(type), contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(if (compact) 24.dp else 28.dp))
                else Box(Modifier.size(if (compact) 44.dp else 52.dp).background(Tokens.Cyan.copy(alpha = 0.16f), RoundedCornerShape(if (compact) 14.dp else 16.dp)), contentAlignment = Alignment.Center) {
                    Icon(typeIcon(type), contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(if (compact) 24.dp else 28.dp))
                }
                Text(
                    if (editId != null) t("Edit playlist") else title(type),
                    style = if (Tokens.minimal) TextStyle(color = Tokens.Text, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold) else TextStyle(color = Tokens.Text, fontSize = if (compact) 26.sp else 30.sp, lineHeight = if (compact) 30.sp else 34.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp),
                )
            }
            Text(help(type), style = TextStyle(color = Tokens.TextSecondary, fontSize = if (compact) Tokens.CaptionSize else Tokens.BodySize, lineHeight = if (compact) 18.sp else 21.sp))
        }
    }
    // Two big tiles, as on the welcome screen: the system's file picker, or Tiviate's own folders.
    @Composable
    fun FileTiles() {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
            ChoiceTile(
                Icons.Rounded.Description,
                fileUri?.let { t("File: ") + Uri.decode(it).substringAfterLast('/') } ?: t("Choose a playlist file"),
                chosen = fileUri != null,
                modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(firstField),
                tag = "choose_file",
            ) {
                try {
                    picker.launch(arrayOf("*/*"))
                } catch (e: ActivityNotFoundException) {
                    showBrowser = true // Fire TV usually has no system file picker
                }
            }
            // Report #154: a TV box whose own file picker doesn't show its USB drive.
            ChoiceTile(Icons.Rounded.Usb, t("Browse folders (USB drives)"), modifier = Modifier.weight(1f).fillMaxHeight(), tag = "browse_folders") { showBrowser = true }
        }
    }
    // Phones: what the provider gave and a name in one panel; the rest under Advanced, folded until opened.
    val nameField = @Composable { label: String -> TvTextField(label, name, { name = it }, tag = "field_name", keyboardType = KeyboardType.Text) }
    val phoneForm = @Composable {
        when (type) {
            PlaylistType.M3U_URL -> {
                FormPanel {
                    TvTextField(t("Playlist address"), url, { url = it }, Modifier.focusRequester(firstField), tag = "field_url", hint = "http://…/playlist.m3u")
                    nameField(t("Name (optional)"))
                }
                AdvancedPanel(listOf(ts("TV guide address/EPG (optional)", "add_playlist"), t("User-Agent")), advancedOpen, { advancedOpen = !advancedOpen }) {
                    TvTextField(ts("TV guide address/EPG (optional)", "add_playlist"), epgUrl, { epgUrl = it }, tag = "field_epg", hint = t("Detected from the playlist when empty"))
                    TvTextField(t("User-Agent"), userAgent, { userAgent = it }, tag = "field_ua", keyboardType = KeyboardType.Text)
                }
            }
            PlaylistType.XTREAM -> {
                FormPanel {
                    TvTextField(t("Server"), server, { server = it }, Modifier.focusRequester(firstField), tag = "field_server", hint = "http://provider.example:8080")
                    TvTextField(t("Username"), username, { username = it }, tag = "field_username", keyboardType = KeyboardType.Text)
                    TvTextField(t("Password"), password, { password = it }, tag = "field_password", password = true)
                    nameField(t("Name (optional)"))
                }
                AdvancedPanel(listOf(t("Backup server addresses"), t("User-Agent"), "HLS"), advancedOpen, { advancedOpen = !advancedOpen }) {
                    TvTextField(t("Backup server addresses"), backups, { backups = it }, tag = "field_backups", hint = "http://backup.example:8080, …", keyboardType = KeyboardType.Uri)
                    TvTextField(t("User-Agent"), userAgent, { userAgent = it }, tag = "field_ua", keyboardType = KeyboardType.Text)
                    ToggleRow(t("Prefer HLS (.m3u8) streams"), preferHls, { preferHls = !preferHls }, tag = "field_hls", icon = Icons.Rounded.Stream)
                }
            }
            PlaylistType.STALKER -> {
                FormPanel {
                    TvTextField(t("Portal address"), url, { url = it }, Modifier.focusRequester(firstField), tag = "field_portal", hint = "http://provider.example:8080/c/")
                    TvTextField(t("MAC address"), username, { username = it }, tag = "field_mac", hint = "00:1A:79:12:34:56", keyboardType = KeyboardType.Text)
                    nameField(t("Name (optional)"))
                }
                AdvancedPanel(listOf(t("Serial number"), t("Device ID"), t("Username"), t("Password"), t("User-Agent")), advancedOpen, { advancedOpen = !advancedOpen }) {
                    TvTextField(t("Serial number"), serial, { serial = it }, tag = "field_serial", keyboardType = KeyboardType.Text)
                    TvTextField(t("Device ID"), deviceId, { deviceId = it }, tag = "field_device_id", keyboardType = KeyboardType.Text)
                    TvTextField(t("Username"), stalkerLogin, { stalkerLogin = it }, tag = "field_stalker_login", keyboardType = KeyboardType.Text)
                    TvTextField(t("Password"), stalkerPassword, { stalkerPassword = it }, tag = "field_stalker_password", password = true)
                    TvTextField(t("User-Agent"), userAgent, { userAgent = it }, tag = "field_ua", keyboardType = KeyboardType.Text)
                }
            }
            PlaylistType.M3U_FILE -> {
                FileTiles()
                FormPanel { nameField(t("Name (optional)")) }
                AdvancedPanel(listOf(ts("TV guide address/EPG (optional)", "add_playlist")), advancedOpen, { advancedOpen = !advancedOpen }) {
                    TvTextField(ts("TV guide address/EPG (optional)", "add_playlist"), epgUrl, { epgUrl = it }, tag = "field_epg")
                }
            }
        }
    }
    // The fields in rounded panels, as in Settings: what the provider gave first, then what can be left empty.
    val form = @Composable {
            when (type) {
                PlaylistType.M3U_URL -> {
                    FormPanel {
                        TvTextField(t("Playlist address"), url, { url = it }, Modifier.focusRequester(firstField), tag = "field_url", hint = "http://…/playlist.m3u")
                    }
                    FormPanel(t("Optional")) {
                        TvTextField(t("Name"), name, { name = it }, tag = "field_name", keyboardType = KeyboardType.Text)
                        TvTextField(ts("TV guide address/EPG (optional)", "add_playlist"), epgUrl, { epgUrl = it }, tag = "field_epg", hint = t("Detected from the playlist when empty"))
                        TvTextField(t("User-Agent"), userAgent, { userAgent = it }, toSave, tag = "field_ua", keyboardType = KeyboardType.Text)
                    }
                }
                PlaylistType.XTREAM -> {
                    FormPanel {
                        TvTextField(t("Server"), server, { server = it }, Modifier.focusRequester(firstField), tag = "field_server", hint = "http://provider.example:8080")
                        TvTextField(t("Username"), username, { username = it }, tag = "field_username", keyboardType = KeyboardType.Text)
                        TvTextField(t("Password"), password, { password = it }, tag = "field_password", password = true)
                    }
                    FormPanel(t("Optional")) {
                        TvTextField(t("Name"), name, { name = it }, tag = "field_name", keyboardType = KeyboardType.Text)
                        // The provider's other addresses, tried when the server doesn't answer.
                        TvTextField(t("Backup server addresses"), backups, { backups = it }, tag = "field_backups", hint = "http://backup.example:8080, …", keyboardType = KeyboardType.Uri)
                        TvTextField(t("User-Agent"), userAgent, { userAgent = it }, tag = "field_ua", keyboardType = KeyboardType.Text)
                        ToggleRow(t("Prefer HLS (.m3u8) streams"), preferHls, { preferHls = !preferHls }, toSave, tag = "field_hls", icon = Icons.Rounded.Stream)
                    }
                }
                PlaylistType.STALKER -> {
                    FormPanel {
                        TvTextField(t("Portal address"), url, { url = it }, Modifier.focusRequester(firstField), tag = "field_portal", hint = "http://provider.example:8080/c/")
                        TvTextField(t("MAC address"), username, { username = it }, tag = "field_mac", hint = "00:1A:79:12:34:56", keyboardType = KeyboardType.Text)
                    }
                    FormPanel(t("Optional")) {
                        // Some portals also check the box's serial number and device ID (Reddit).
                        TvTextField(t("Serial number"), serial, { serial = it }, tag = "field_serial", keyboardType = KeyboardType.Text)
                        TvTextField(t("Device ID"), deviceId, { deviceId = it }, tag = "field_device_id", keyboardType = KeyboardType.Text)
                        TvTextField(t("Username"), stalkerLogin, { stalkerLogin = it }, tag = "field_stalker_login", keyboardType = KeyboardType.Text)
                        TvTextField(t("Password"), stalkerPassword, { stalkerPassword = it }, tag = "field_stalker_password", password = true)
                        TvTextField(t("Name"), name, { name = it }, tag = "field_name", keyboardType = KeyboardType.Text)
                        TvTextField(t("User-Agent"), userAgent, { userAgent = it }, toSave, tag = "field_ua", keyboardType = KeyboardType.Text)
                    }
                }
                PlaylistType.M3U_FILE -> {
                    FileTiles()
                    FormPanel(t("Optional")) {
                        TvTextField(t("Name"), name, { name = it }, tag = "field_name", keyboardType = KeyboardType.Text)
                        TvTextField(ts("TV guide address/EPG (optional)", "add_playlist"), epgUrl, { epgUrl = it }, toSave, tag = "field_epg")
                    }
                }
            }
    }
    val buttons = @Composable {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            error?.let { Text(it, modifier = Modifier.padding(horizontal = 4.dp), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize)) }
            Row(horizontalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
                ActionButton(if (editId != null) t("Save changes") else t("Add playlist"), onClick = ::save, modifier = Modifier.focusRequester(saveButton).minimalTouchTarget(), primary = true, tag = "save_playlist")
                ActionButton(t("Cancel"), onClick = { nav.back() }, modifier = Modifier.minimalTouchTarget())
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = Tokens.SafeMargin).testTag("add_playlist_screen")) {
        if (maxWidth < 600.dp) {
            // Phones: Back at the top (where Cancel was), the fields scrolling, and Add playlist pinned at the bottom
            // within the thumb's reach, above the keyboard (it sat at the end of the form, out of sight).
            Column(Modifier.fillMaxSize()) {
                val back = t("Back")
                FocusSurface(
                    onClick = { nav.back() },
                    modifier = Modifier.padding(top = 12.dp).size(if (Tokens.minimal) 48.dp else 44.dp).testTag("add_playlist_back").semantics { contentDescription = back },
                    shape = CircleShape, container = Tokens.Surface, scale = 1.05f,
                ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = Tokens.Text, modifier = Modifier.align(Alignment.Center).size(22.dp)) }
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 14.dp),
                ) { header(true); phoneForm() }
                Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    error?.let { Text(it, modifier = Modifier.padding(horizontal = 4.dp).testTag("add_playlist_error"), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize)) }
                    FocusSurface(
                        onClick = ::save,
                        modifier = Modifier.fillMaxWidth().height(if (Tokens.minimal) 48.dp else 54.dp).focusRequester(saveButton).testTag("save_playlist"),
                        shape = Tokens.PillShape, container = Tokens.Cyan, focusedContainer = Tokens.Text, scale = 1.02f,
                    ) {
                        Text(
                            if (editId != null) t("Save changes") else t("Add playlist"), modifier = Modifier.align(Alignment.Center),
                            style = TextStyle(color = Tokens.Background, fontSize = 16.sp, fontWeight = FontWeight.Bold),
                        )
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(
                    Modifier.width(370.dp).verticalScroll(rememberScrollState()).padding(vertical = Tokens.SafeMargin),
                    verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 12.dp else 18.dp),
                ) {
                    header(false)
                    if (phoneHelp) PhonePanel(
                        PhoneLink.Form.PLAYLIST, ::fromPhone, Modifier.fillMaxWidth(),
                        startType = phoneName(type),
                        onType = { picked -> fromPhoneName(picked)?.takeIf { it != type }?.let { type = it; error = null; typeFromPhone++ } },
                    )
                }
                // The fields scroll; Add playlist and Cancel stay in view below them.
                Column(Modifier.weight(1f).fillMaxHeight().padding(bottom = Tokens.SafeMargin)) {
                    val formScroll = rememberScrollState()
                    Column(
                        // Minimalist: fields cut by the area's edges fade out, more room after the last one, and a gap
                        // above the buttons (the last label touched them).
                        Modifier.weight(1f).fillMaxWidth()
                            .then(if (Tokens.minimal) Modifier.verticalEdgeFade(formScroll) else Modifier)
                            .verticalScroll(formScroll).padding(top = Tokens.SafeMargin, bottom = if (Tokens.minimal) 18.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 10.dp else 14.dp),
                    ) { form() }
                    if (Tokens.minimal) Spacer(Modifier.height(8.dp))
                    buttons()
                }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { firstField.requestFocus() } }
}

/** A rounded panel of fields, as Settings groups its rows; [title] over the ones that can stay empty. */
@Composable
private fun FormPanel(title: String? = null, content: @Composable () -> Unit) {
    // Minimalist: no panel (a card holding filled fields was a card inside a card): only the fields are filled; a titled
    // group gets a thin line above its title.
    val minimal = Tokens.minimal
    Column(
        if (minimal) Modifier.fillMaxWidth().then(if (title != null) Modifier.drawBehind { drawLine(Tokens.Outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(top = 10.dp) else Modifier)
        else Modifier.fillMaxWidth().background(Tokens.Surface, RoundedCornerShape(24.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(if (minimal) 10.dp else 12.dp),
    ) {
        title?.let { Text(it, modifier = Modifier.padding(start = 2.dp), style = if (minimal) TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) else TextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold)) }
        content()
    }
}

/**
 * Phones: a panel of fields most people leave empty, folded to one row that names them; a tap opens it. Its title is
 * "Advanced", as in Settings.
 */
@Composable
private fun AdvancedPanel(fields: List<String>, open: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    val minimal = Tokens.minimal
    // Minimalist: flat like [FormPanel], a thin line above it instead of a filled panel.
    Column(
        if (minimal) Modifier.fillMaxWidth().drawBehind { drawLine(Tokens.Outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }.padding(vertical = 4.dp)
        else Modifier.fillMaxWidth().background(Tokens.Surface, RoundedCornerShape(24.dp)).padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        FocusSurface(
            onClick = onToggle, modifier = Modifier.fillMaxWidth().then(if (minimal) Modifier.heightIn(min = 48.dp) else Modifier).testTag("form_advanced"),
            container = androidx.compose.ui.graphics.Color.Transparent, shape = if (minimal) Tokens.SmallShape else RoundedCornerShape(16.dp), scale = 1f,
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(t("Advanced"), style = if (minimal) TextStyle(color = Tokens.TextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) else TextStyle(color = Tokens.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold))
                    if (!open) Text(fields.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
                }
                Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null, tint = Tokens.TextSecondary, modifier = Modifier.size(24.dp))
            }
        }
        if (open) Column(Modifier.padding(top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(if (minimal) 10.dp else 12.dp)) { content() }
    }
}

/** A big tile, as on the welcome screen: an icon over its words; [chosen] (a file picked) fills the badge with a tick. */
@Composable
private fun ChoiceTile(icon: ImageVector, text: String, modifier: Modifier = Modifier, chosen: Boolean = false, tag: String, onClick: () -> Unit) {
    if (Tokens.minimal) {
        // Minimalist: a flat square-ish tile, the icon without its badge (a tick in the accent once a file is chosen).
        FocusSurface(onClick = onClick, modifier = modifier.heightIn(min = 88.dp).testTag(tag), shape = Tokens.Shape, container = Tokens.Surface, scale = 1.03f) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(if (chosen) Icons.Rounded.Check else icon, contentDescription = null, tint = Tokens.Cyan, modifier = Modifier.size(24.dp))
                Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = if (chosen) Tokens.Cyan else Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
            }
        }
        return
    }
    FocusSurface(onClick = onClick, modifier = modifier.heightIn(min = 124.dp).testTag(tag), shape = RoundedCornerShape(22.dp), container = Tokens.Surface, scale = 1.03f) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(44.dp).background(if (chosen) Tokens.Cyan else Tokens.Cyan.copy(alpha = 0.16f), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                Icon(if (chosen) Icons.Rounded.Check else icon, contentDescription = null, tint = if (chosen) Tokens.Background else Tokens.Cyan, modifier = Modifier.size(24.dp))
            }
            Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize, fontWeight = FontWeight.SemiBold))
        }
    }
}

/** The same icons as the welcome screen's cards and Settings → Playlists. */
private fun typeIcon(type: PlaylistType): ImageVector = when (type) {
    PlaylistType.M3U_URL -> Icons.Rounded.Link
    PlaylistType.XTREAM -> Icons.Rounded.Key
    PlaylistType.STALKER -> Icons.Rounded.Router
    PlaylistType.M3U_FILE -> Icons.Rounded.Description
}

/** The kinds of playlist as the phone's page names them ([PhoneLink.TYPES]). */
private fun phoneName(type: PlaylistType) = when (type) {
    PlaylistType.XTREAM -> "xtream"
    PlaylistType.M3U_URL -> "m3u"
    PlaylistType.M3U_FILE -> "file"
    PlaylistType.STALKER -> "stalker"
}

private fun fromPhoneName(name: String): PlaylistType? = PlaylistType.entries.firstOrNull { phoneName(it) == name }

private fun title(type: PlaylistType) = when (type) {
    PlaylistType.M3U_URL -> t("M3U link")
    PlaylistType.XTREAM -> t("Xtream Codes")
    PlaylistType.M3U_FILE -> t("Local file")
    PlaylistType.STALKER -> t("Stalker portal")
}

private fun help(type: PlaylistType) = when (type) {
    PlaylistType.M3U_URL -> t("Enter the playlist address your provider gave you. The TV guide is picked up automatically when the playlist includes one.")
    PlaylistType.XTREAM -> t("Enter the login details from your provider. Channels, groups and the TV guide are loaded automatically.")
    PlaylistType.M3U_FILE -> t("Pick an .m3u or .m3u8 file stored on this device or on a USB drive.")
    PlaylistType.STALKER -> t("Enter the portal address and the MAC address your provider registered for you. Channels and groups load automatically; for the TV guide, add your provider's XMLTV link in Settings → TV guide.")
}

private fun validate(type: PlaylistType, url: String, server: String, user: String, pass: String, file: String?): String? = when (type) {
    PlaylistType.M3U_URL -> if (!url.trim().startsWith("http://") && !url.trim().startsWith("https://")) "Enter an address starting with http:// or https://" else null
    PlaylistType.XTREAM -> if (server.isBlank() || user.isBlank() || pass.isBlank()) t("Server, username and password are all required") else null
    PlaylistType.M3U_FILE -> if (file == null) t("Choose a playlist file first") else null
    PlaylistType.STALKER -> when {
        url.isBlank() -> t("Enter the portal address your provider gave you")
        StalkerUrls.mac(user) == null -> t("Enter the MAC address, for example 00:1A:79:12:34:56")
        else -> null
    }
}

private fun defaultName(address: String): String =
    address.substringAfter("://").substringBefore('/').substringBefore(':').ifBlank { t("My playlist") }
