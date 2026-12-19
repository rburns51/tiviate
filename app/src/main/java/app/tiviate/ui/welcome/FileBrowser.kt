package app.tiviate.ui.welcome

import app.tiviate.ui.minimalTouchTarget
import app.tiviate.ui.player.tryFocus
import app.tiviate.ui.components.ListFocusRoom
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.focus.focusRequester
import app.tiviate.ui.components.verticalEdgeFade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.tv.material3.Text
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.components.FocusSurface
import app.tiviate.ui.theme.Tokens
import java.io.File
import app.tiviate.ui.t

/**
 * Minimal file browser for devices without a system document picker (most Fire TV models).
 * Lists folders and .m3u/.m3u8 files on shared storage.
 */
@Composable
fun FileBrowser(onPicked: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.READ_EXTERNAL_STORAGE) }
    // Up to /storage, where USB drives and SD cards are (report #154), when the device lets Tiviate list it. Looked
    // at again once storage access is allowed: before that /storage looks empty (report #162, Android 9).
    val root = remember(granted) { File("/storage").takeIf { it.listFiles()?.isNotEmpty() == true } ?: Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(File(Environment.getExternalStorageDirectory(), Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory } ?: Environment.getExternalStorageDirectory()) }
    // USB drives and cards, wherever the box mounts them, one press away from any folder.
    val drives = remember(granted) { storageRoots(listOf(File("/storage"), File("/mnt/usb"), File("/mnt/media_rw"))) }

    val entries = remember(dir, granted) {
        dir.listFiles().orEmpty()
            .filter { it.isDirectory || it.extension.lowercase() in setOf("m3u", "m3u8") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    // Back closes the browser only (it also left the form behind it).
    androidx.activity.compose.BackHandler(onBack = onCancel)
    // A folder opened (or Up one folder): the focus goes to the new list's first row. The row pressed was gone, and the
    // focus fell to Cancel.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val firstRow = remember { androidx.compose.ui.focus.FocusRequester() }
    var moved by remember { mutableStateOf(false) }
    // On opening, the focus goes to the first row too (Cancel when the folder shows nothing): the form's Local file
    // button that opened the browser is gone, and the focus was left on nothing visible.
    val cancelFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var opened by remember { mutableStateOf(false) }
    val hasRows = (dir != root && dir.parentFile != null) || drives.any { it != dir } || entries.isNotEmpty()
    LaunchedEffect(dir) {
        if (opened && !moved) return@LaunchedEffect
        val first = !opened
        opened = true
        moved = false
        if (first) {
            val target = if (hasRows) firstRow else cancelFocus
            repeat(60) { if (target.tryFocus()) return@LaunchedEffect; kotlinx.coroutines.delay(16) }
            return@LaunchedEffect
        }
        listState.scrollToItem(0)
        app.tiviate.ui.player.focusSoon(firstRow)
    }
    val open = { d: File -> moved = true; dir = d }
    Column(Modifier.fillMaxSize().padding(Tokens.SafeMargin), verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 8.dp else 12.dp)) {
        Text(t("Choose a playlist file"), style = TextStyle(color = Tokens.Text, fontSize = Tokens.TitleSize, fontWeight = FontWeight.SemiBold))
        Text(dir.absolutePath, style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize))
        if (!granted) Text(t("Allow storage access to browse files."), style = TextStyle(color = Tokens.Danger, fontSize = Tokens.BodySize))
        // Minimalist: rows cut by the list's edges fade out, and Cancel keeps a gap from the last row.
        LazyColumn(Modifier.weight(1f).then(if (Tokens.minimal) Modifier.verticalEdgeFade(listState) else Modifier), state = listState, verticalArrangement = Arrangement.spacedBy(if (Tokens.minimal) 2.dp else 6.dp), contentPadding = ListFocusRoom) {
            val up = dir != root && dir.parentFile != null
            if (up) {
                item(key = "..") { Entry("⬆  Up one folder", Modifier.focusRequester(firstRow)) { open(dir.parentFile!!) } }
            }
            val shownDrives = drives.filter { it != dir }
            itemsIndexed(shownDrives, key = { _, d -> "drive:" + d.absolutePath }) { i, d -> Entry("💾  ${d.name}", if (!up && i == 0) Modifier.focusRequester(firstRow) else Modifier) { open(d) } }
            itemsIndexed(entries, key = { _, f -> f.absolutePath }) { i, f ->
                Entry(if (f.isDirectory) "📁  ${f.name}" else "📄  ${f.name}", if (!up && shownDrives.isEmpty() && i == 0) Modifier.focusRequester(firstRow) else Modifier) {
                    if (f.isDirectory) open(f) else onPicked(f.absolutePath)
                }
            }
        }
        ActionButton(t("Cancel"), onClick = onCancel, modifier = Modifier.focusRequester(cancelFocus).then(if (Tokens.minimal) Modifier.padding(top = 4.dp) else Modifier).minimalTouchTarget())
    }
}

/** The folders of USB drives and memory cards under [bases] that can be read (not the phone's own storage). */
internal fun storageRoots(bases: List<File>): List<File> =
    bases.flatMap { base -> base.listFiles().orEmpty().filter { it.isDirectory && it.name != "emulated" && it.name != "self" && it.canRead() } }
        .sortedBy { it.name.lowercase() }

@Composable
private fun Entry(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (Tokens.minimal) {
        // Minimalist: a compact square-ish row, 48 dp tall at least on touch screens.
        val touch = app.tiviate.ui.LocalFormFactor.current != app.tiviate.ui.FormFactor.TV
        FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = if (touch) 48.dp else Tokens.RowMinHeight), shape = Tokens.SmallShape, container = androidx.compose.ui.graphics.Color.Transparent, scale = 1.01f) {
            Text(label, modifier = Modifier.align(androidx.compose.ui.Alignment.CenterStart).padding(horizontal = Tokens.RowPadH, vertical = Tokens.RowPadV), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
        }
        return
    }
    FocusSurface(onClick = onClick, modifier = modifier.fillMaxWidth(), scale = 1.01f) {
        Text(label, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = TextStyle(color = Tokens.Text, fontSize = Tokens.BodySize))
    }
}
