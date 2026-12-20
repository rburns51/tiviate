package app.tiviate.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.tiviate.data.AppSettings
import app.tiviate.data.record.AutoDelete
import app.tiviate.data.record.AutoDeleteRunner
import app.tiviate.data.record.RecordingsLibraryStore
import app.tiviate.ui.LocalGraph
import app.tiviate.ui.components.ActionButton
import app.tiviate.ui.library.noticeText
import app.tiviate.ui.player.focusSoon
import app.tiviate.ui.t
import app.tiviate.ui.tf
import app.tiviate.ui.theme.Tokens
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * Sedate TV: Settings, Recording, Automatic deletion. Every rule is off by default. A sentence under the heading always
 * says what the rules do; a change that would delete recordings right away asks first, with their count. Rules that
 * arrive any other way (a restored backup, a synced setup) don't run on this device until allowed here
 * ([AutoDelete.mayRun]).
 */

private val KEEP_LAST = listOf(0, 1, 2, 3, 5, 10)
private val DAYS = listOf(0, 7, 14, 30, 60, 90)
private val FREE_GB = listOf(0, 1, 2, 5, 10, 20, 50)
/** A series' own number: -1 = the same as every series ([KEEP_LAST]), 0 = all, then the counts. */
private val SERIES_KEEP = listOf(-1) + KEEP_LAST

private fun <T> List<T>.nextAfter(current: T): T = this[(indexOf(current).coerceAtLeast(0) + 1) % size]

/** A change that would delete recordings now, waiting for the viewer's answer. */
private class Pending(val tag: String, val change: (AppSettings) -> AppSettings, val rules: AutoDelete.Rules, val count: Int)

@Composable
internal fun AutoDeleteRows() {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle(graph.settings.latest)
    val library by RecordingsLibraryStore.version.collectAsStateWithLifecycle()
    val rules = AutoDeleteRunner.rulesOf(settings)
    val agreed = remember(library) { RecordingsLibraryStore.agreed(context) }
    val running = AutoDelete.mayRun(rules, agreed)
    var pending by remember { mutableStateOf<Pending?>(null) }
    var backTo by remember { mutableStateOf<String?>(null) }
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    fun focusOf(tag: String) = rowFocus.getOrPut(tag) { FocusRequester() }
    LaunchedEffect(backTo) { backTo?.let { focusSoon(focusOf(it)); backTo = null } }

    /** Applies [change] at once when it deletes nothing now that the rules in force would not; otherwise asks first. */
    fun propose(tag: String, change: (AppSettings) -> AppSettings) {
        scope.launch {
            val current = graph.settings.settings.first()
            val next = AutoDeleteRunner.rulesOf(change(current))
            val before = AutoDeleteRunner.rulesOf(current)
            val inForce = if (AutoDelete.mayRun(before, RecordingsLibraryStore.agreed(context))) AutoDeleteRunner.preview(context, before).mapTo(HashSet()) { it.recording.id } else emptySet()
            val now = if (next.anyOn) AutoDeleteRunner.preview(context, next) else emptyList()
            if (now.none { it.recording.id !in inForce }) {
                graph.settings.update(change)
                RecordingsLibraryStore.agree(context, next)
            } else {
                pending = Pending(tag, change, next, now.size)
            }
        }
    }

    Part("ad_h") { Heading(t("Automatic deletion")) }
    val ask = pending
    if (ask != null) {
        AutoDeleteQuestion(
            ask.count,
            onYes = {
                pending = null
                backTo = ask.tag
                scope.launch {
                    graph.settings.update(ask.change)
                    RecordingsLibraryStore.agree(context, ask.rules)
                    // The viewer said yes to deleting now: it runs now, not at the next recording.
                    graph.appScope.launch { AutoDeleteRunner.run(context) }
                }
            },
            onNo = { pending = null; backTo = ask.tag },
        )
        return
    }

    // What the rules would delete now, for the sentence (read off the main thread).
    val dueNow by produceState(0, rules, agreed, library) { value = if (running) AutoDeleteRunner.preview(context, rules).size else 0 }
    Caption(summary(rules, running, dueNow, context))
    if (rules.anyOn && !running) {
        ActionButton(
            t("Allow automatic deletion on this device"),
            { propose("auto_delete_allow") { it } },
            Modifier.padding(horizontal = Tokens.RowPadH).focusRequester(focusOf("auto_delete_allow")),
            tag = "setting_auto_delete_allow",
        )
    }

    ValueRow(
        t("Episodes each series keeps"),
        if (settings.autoDeleteKeepLast == 0) t("All") else tf("Last %d", settings.autoDeleteKeepLast),
        "setting_auto_delete_keep_last",
        caption = t("For programmes recorded with Record series. Older episodes are deleted when a new one is recorded."),
        modifier = Modifier.focusRequester(focusOf("keep")),
    ) { propose("keep") { it.copy(autoDeleteKeepLast = KEEP_LAST.nextAfter(it.autoDeleteKeepLast)) } }

    val series = remember(settings.seriesRecordings) { AutoDelete.seriesOf(settings.seriesRecordings).sortedBy { it.title.lowercase() } }
    series.forEach { s ->
        val own = rules.perSeries[s.key] ?: -1
        val tag = "series:${s.key}"
        ValueRow(
            s.title,
            when (own) { -1 -> t("Same as above"); 0 -> t("All"); else -> tf("Last %d", own) },
            "setting_auto_delete_series",
            modifier = Modifier.focusRequester(focusOf(tag)),
        ) {
            propose(tag) {
                val map = AutoDelete.decodePerSeries(it.autoDeleteKeepLastPerSeries).toMutableMap()
                when (val n = SERIES_KEEP.nextAfter(map[s.key] ?: -1)) { -1 -> map.remove(s.key); else -> map[s.key] = n }
                it.copy(autoDeleteKeepLastPerSeries = AutoDelete.encodePerSeries(map))
            }
        }
    }

    ValueRow(
        t("Delete recordings older than"),
        if (settings.autoDeleteAfterDays == 0) t("Never") else tf("%d days", settings.autoDeleteAfterDays),
        "setting_auto_delete_days",
        modifier = Modifier.focusRequester(focusOf("days")),
    ) { propose("days") { it.copy(autoDeleteAfterDays = DAYS.nextAfter(it.autoDeleteAfterDays)) } }

    ValueRow(
        t("Delete the oldest when free space is under"),
        if (settings.autoDeleteBelowFreeGb == 0) t("Off") else android.text.format.Formatter.formatShortFileSize(context, settings.autoDeleteBelowFreeGb * AutoDeleteRunner.GB),
        "setting_auto_delete_space",
        caption = t("Free space where recordings are saved. Only recordings saved there are deleted."),
        modifier = Modifier.focusRequester(focusOf("space")),
    ) { propose("space") { it.copy(autoDeleteBelowFreeGb = FREE_GB.nextAfter(it.autoDeleteBelowFreeGb)) } }

    val last = remember(library) { RecordingsLibraryStore.notices(context).firstOrNull() }
    if (last != null) {
        val day = android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(last.atMs))
        Caption(tf("Last deleted on %1\$s: %2\$s", day, noticeText(last, context)))
    }
}

/** The one plain sentence on what the rules do (and how many recordings they would delete now). */
private fun summary(rules: AutoDelete.Rules, running: Boolean, dueNow: Int, context: android.content.Context): String {
    if (!rules.anyOn) return t("Off. Recordings stay until you delete them. Each rule below is off until you change it.")
    if (!running) return t("These rules came from a backup or another device. They don't delete anything on this device until you allow them here.")
    val parts = buildList {
        if (rules.keepLast > 0) add(tf("each series keeps its last %d episodes", rules.keepLast))
        else if (rules.perSeries.values.any { it > 0 }) add(t("some series keep only their last episodes"))
        if (rules.olderThanDays > 0) add(tf("recordings older than %d days are deleted", rules.olderThanDays))
        if (rules.minFreeBytes > 0) add(tf("the oldest are deleted when less than %s is free", android.text.format.Formatter.formatShortFileSize(context, rules.minFreeBytes)))
    }
    val now = when (dueNow) {
        0 -> ""
        1 -> " " + t("1 recording is due to be deleted at the next check.")
        else -> " " + tf("%d recordings are due to be deleted at the next check.", dueNow)
    }
    return tf("On: %s. Recordings marked Keep, and any being played or recorded, are never deleted.", parts.joinToString("; ")) + now
}

/** The question before a change deletes recordings right away. */
@Composable
private fun AutoDeleteQuestion(count: Int, onYes: () -> Unit, onNo: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusSoon(first) }
    androidx.activity.compose.BackHandler { onNo() }
    val minimal = Tokens.minimal
    Column(
        Modifier.fillMaxWidth().background(Tokens.Surface, Tokens.Shape).padding(if (minimal) 16.dp else 24.dp).testTag("auto_delete_question"),
        verticalArrangement = Arrangement.spacedBy(if (minimal) Tokens.Gap else 12.dp),
    ) {
        Text(
            if (count == 1) t("Delete 1 recording now?") else tf("Delete %d recordings now?", count),
            style = TextStyle(color = Tokens.Text, fontSize = Tokens.HeadingSize, fontWeight = FontWeight.SemiBold),
        )
        Text(
            if (count == 1) t("This setting deletes 1 finished recording right away, and later ones when they reach the limit.")
            else tf("This setting deletes %d finished recordings right away, and later ones when they reach the limit.", count),
            style = TextStyle(color = Tokens.TextSecondary, fontSize = Tokens.CaptionSize, lineHeight = 17.sp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(if (minimal) 8.dp else 12.dp)) {
            // Sedate TV (round 6): the safe choice first, with the focus.
            ActionButton(t("Cancel"), onNo, Modifier.focusRequester(first), tag = "auto_delete_no")
            ActionButton(t("Delete and turn on"), onYes, primary = !minimal, danger = minimal, tag = "auto_delete_yes")
        }
    }
}
