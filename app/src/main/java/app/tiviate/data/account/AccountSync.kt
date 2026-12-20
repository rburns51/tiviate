package app.tiviate.data.account

import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import app.tiviate.data.SettingsStore
import app.tiviate.data.backup.SyncEngine
import app.tiviate.data.db.TiviateDatabase
import app.tiviate.ui.t
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** What the account sync is doing, for the Settings screen. [problem]: one line a viewer can read, or null. */
data class AccountSyncStatus(val syncing: Boolean = false, val lastSyncedAt: Long? = null, val problem: String? = null)

/** What only the app can do after documents were applied. */
interface AccountLocal {
    /** Loads one playlist's channels again (its address or login changed, or it is new here). */
    suspend fun reloadPlaylist(id: Long)
    /** Loads the guides (and films) again, in the background. */
    suspend fun loadGuides()
    /** The reminders changed: schedule the new ones, cancel the removed ones. */
    suspend fun remindersChanged()
}

/**
 * Keeps this TV's data in step with its account on a Sedate TV server, document by document (contract: the server
 * repo's docs/API.md, section 4). One pass: pull what changed since the cursor and apply it row by row, then send what
 * changed here since the last sync, each change checked against the version this TV last saw. The server orders
 * every write, so nothing depends on the TVs' clocks.
 */
class AccountSync(
    private val db: TiviateDatabase,
    private val settings: SettingsStore,
    private val session: AccountSession,
    private val api: AccountApi,
    private val local: AccountLocal,
    private val clock: () -> Long = System::currentTimeMillis,
    /** This box, for its own settings document and the settings catalog; null: neither is synced. */
    box: BoxIdentity? = null,
) : AccountFirstSync {

    private val boxes = box?.let { BoxSettings(settings, it) }

    private val record = HashMap<DocId, AccountDocEntity>()
    private val dirty = HashSet<DocId>()
    /**
     * The base of this box's own document: the `settings` map of the version it last wrote or applied, for the
     * three-way merge (see [BoxSettings.apply]). Kept with the record; null when there is none yet.
     */
    private var boxBase: JSONObject? = null
    private var boxBaseDirty = false
    private val docs = AccountDocs(db, settings, known = { it in record })
    private val lock = Mutex()
    /** Goes up at every wipe: a pass that started before it stops without writing anything back. */
    @Volatile private var generation = 0
    @Volatile private var applying = false

    private val _status = MutableStateFlow(AccountSyncStatus())
    val status: StateFlow<AccountSyncStatus> = _status

    private var failures = 0
    @Volatile private var nextTryAt = 0L

    init {
        session.onWipe { wipe() }
    }

    /** The first sync after sign-in: [onStep] says which step started; a pass that did not finish throws. */
    override suspend fun run(onStep: (Int) -> Unit) {
        if (!syncNow(onStep)) throw java.io.IOException("account sync did not finish")
    }

    /** One pass now, whatever the backoff; false when it didn't finish (offline, signed out). Never throws. */
    suspend fun syncNow(onStep: (Int) -> Unit = {}): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { lock.withLock {
        val started = generation
        _status.value = _status.value.copy(syncing = true)
        try {
            val problem = pass(onStep, started)
            failures = 0
            nextTryAt = 0
            _status.value = AccountSyncStatus(false, clock(), problem)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: AccountRejected) {
            _status.value = AccountSyncStatus()
            session.rejected(e.wipe)
            false
        } catch (e: Exception) {
            // Offline or the server is away: silent, local data stays usable; tried again later, less and less often.
            failures++
            nextTryAt = clock() + (30_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(PERIOD_MS)
            app.tiviate.data.EventLog.note("Account", "sync failed: ${e.javaClass.simpleName}")
            _status.value = _status.value.copy(syncing = false)
            false
        }
    } }

    /**
     * Syncs on its own: now, every 15 minutes, and about 10 seconds after a change to synced data here. [onForeground]
     * adds one when the app comes back on screen.
     */
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(SYNCED_TABLES) {
            override fun onInvalidated(tables: Set<String>) { if (!applying) changed.tryEmit(Unit) }
        })
        scope.launch { settings.settings.map { s -> s }.distinctUntilChanged().drop(1).collect { if (!applying) changed.tryEmit(Unit) } }
        // Signed out ("keep" or "remove"): the record goes, so a later sign-in starts with the first sign-in rules.
        scope.launch {
            var signedIn = false
            session.info.collect { info ->
                if (info == null && signedIn) lock.withLock { forget() }
                signedIn = info != null
            }
        }
        scope.launch { changed.debounce(CHANGE_DELAY_MS).collect { maybe() } }
        scope.launch { while (true) { maybe(); delay(PERIOD_MS) } }
    }

    fun onForeground(scope: CoroutineScope) { scope.launch { maybe() } }

    private suspend fun maybe() {
        if (clock() < nextTryAt || session.info.value == null) return
        syncNow()
    }

    private suspend fun forget() {
        record.clear(); dirty.clear()
        boxBase = null; boxBaseDirty = false
        db.withTransaction { db.account().clear(); db.account().clearMeta() }
    }

    /** Runs after the session forgot the token: needs nothing from the server. */
    private suspend fun wipe() {
        generation++
        record.clear(); dirty.clear()
        boxBase = null; boxBaseDirty = false
        docs.wipe()
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** Returns a problem line for the status, or null. */
    private suspend fun pass(onStep: (Int) -> Unit, started: Int): String? {
        val info = session.info.value ?: return null
        session.token() ?: return null
        val dao = db.account()
        val signIn = info.accountId + "/" + info.deviceId
        if (dao.meta(ACCOUNT) != signIn) {
            // A new sign-in (each one is a new device id), same account or another: start from nothing, so the first
            // sign-in rules apply (union of sets, the account's settings) and nothing here counts as removed there.
            db.withTransaction { dao.clear(); dao.clearMeta(); dao.putMeta(AccountMetaEntity(ACCOUNT, signIn)) }
        }
        record.clear(); dirty.clear()
        dao.all().associateByTo(record) { DocId(it.collection, it.key) }
        boxBase = dao.meta(BOX_BASE)?.let { runCatching { JSONObject(it) }.getOrNull() }
        boxBaseDirty = false
        var problem: String? = null

        // 1. Pull everything since the cursor.
        onStep(0)
        var since = dao.meta(CURSOR)?.toLongOrNull() ?: 0L
        val pulled = LinkedHashMap<DocId, RemoteDoc>()
        var resync = false
        while (true) {
            val page = api.pull(since)
            if (page.resync && !resync) { resync = true; since = 0; pulled.clear(); continue }
            for (item in page.items) pulled[item.id] = item
            if (page.cursor <= since && page.more) break // a server that doesn't move on: never loop
            since = page.cursor
            if (!page.more) break
        }
        if (resync) {
            // Anything the server no longer has is, here, something to send again: never something to delete.
            for (id in record.keys.toList()) if (id !in pulled) { record.remove(id); dirty += id }
            for ((id, item) in pulled) record[id]?.let { if (it.version > item.version) { record.remove(id); dirty += id } }
        }

        // 2. Apply it, row by row: playlists and guides first (they load), then everything that points at them.
        applying = true
        try {
            var before = docs.export()
            val (first, rest) = pulled.values.sortedBy { order(it.id.collection) }.partition { it.id.collection in FIRST }
            docs.begin()
            for (item in first) take(item, before, fromPush = false)
            val loaded = docs.end()
            afterBatch(loaded, onGuides = { onStep(1) })
            onStep(2)
            // Loading a playlist takes a while: an edit made here meanwhile counts as this TV's, not as unchanged.
            if (loaded.reload.isNotEmpty()) before = docs.export()
            // Profiles on their own: a TV that had none watches as the first one before its rows arrive.
            val (profiles, others) = rest.partition { it.id.collection == AccountDocs.PROFILES }
            docs.begin()
            for (item in profiles) take(item, before, fromPush = false)
            afterBatch(docs.end())
            docs.begin()
            for (item in others) take(item, before, fromPush = false)
            afterBatch(docs.end())
            retryHeld()
            if (generation != started) return null
            save(since)

            // 3. Send what changed here. A TV with no playlist (new, or wiped) only takes.
            var mass = false
            var notSaved = false
            val skip = HashSet<DocId>()
            for (round in 0 until MAX_ROUNDS) {
                val now = docs.export()
                // This box's own settings and the catalog go even from a TV with no playlist (they are its own).
                val changes = (if (now.hasPlaylists) changes(now, skip) else emptyList()) + boxChanges(info.deviceId, skip)
                if (changes.isEmpty()) break
                for (chunk in changes.chunked(CHUNK)) {
                    val results = api.push(chunk)
                    docs.begin()
                    for ((c, r) in chunk.zip(results)) when (r) {
                        is PushResult.Ok -> {
                            remember(c.id, r.version, if (c.deleted) null else c.value, c.deleted, pending = false)
                            if (boxes != null && c.id == boxes.docId) setBoxBase(c.value as? JSONObject)
                        }
                        // No item: the document is not on the server any more; sent again with base 0 next round.
                        is PushResult.Conflict -> if (r.item != null) take(r.item, now, fromPush = true) else { record.remove(c.id); dirty += c.id }
                        is PushResult.Refused -> {
                            skip += c.id
                            if (r.reason == "mass_delete") {
                                mass = true
                                // Kept on the account: put it back here too.
                                record[c.id]?.let { rec -> if (!rec.deleted && docs.apply(c.id, value(rec.raw)) == AccountDocs.Applied.HELD) remember(c.id, rec.version, value(rec.raw), false, pending = true) }
                            } else {
                                if (!c.deleted) notSaved = true
                                problem = t("Some of this TV's setup could not be saved to the account because it is too large.")
                            }
                        }
                    }
                    afterBatch(docs.end())
                    if (generation != started) return null
                    save(null)
                }
            }
            if (mass) problem = t("Many items were removed at once on this TV, so they were kept on the account and put back here.")

            // 4. What follows a removal made on purpose (a playlist or a profile removed, profiles turned on): cleaned
            // up on the account in small batches, once everything new from this TV is there.
            val final = docs.export()
            if (final.hasPlaylists && !notSaved && changes(final, skip).isEmpty()) {
                cleanUp(final)
                if (generation != started) return null
            }
        } finally {
            applying = false
        }
        return problem
    }

    /**
     * This box's document when it would say something the account's copy doesn't (a per-box setting changed here, a
     * key the account lacks, a new app version or sign-in), and the settings catalog when the account has none for
     * this app version. Other boxes' documents are never touched.
     */
    private suspend fun boxChanges(deviceId: String, skip: Set<DocId>): List<Change> {
        val b = boxes ?: return emptyList()
        val out = ArrayList<Change>()
        if (b.docId !in skip) {
            val rec = record[b.docId]
            val server = if (rec == null || rec.deleted) null else value(rec.raw) as? JSONObject
            val want = b.desired(b.local(), server, deviceId, clock())
            if (server == null || !b.same(want, server)) out += Change(b.docId, want, false, rec?.version ?: 0)
        }
        val cat = record[b.catalogId]
        if (b.catalogId !in skip && (cat == null || cat.deleted)) {
            out += Change(b.catalogId, SettingsCatalog.build(b.box.versionCode, b.box.appVersion), false, cat?.version ?: 0)
        }
        return out
    }

    private fun order(collection: String) = AccountDocs.COLLECTIONS.indexOf(collection).let { if (it < 0) Int.MAX_VALUE else it }

    /** Documents held back earlier (a playlist that had not loaded, a profile not here yet) are tried again. */
    private suspend fun retryHeld() {
        val held = record.values.filter { it.pending && !it.deleted }.sortedBy { order(it.collection) }
        if (held.isEmpty()) return
        docs.begin()
        for (rec in held) {
            val id = DocId(rec.collection, rec.key)
            if (docs.apply(id, value(rec.raw)) == AccountDocs.Applied.DONE) { record[id] = rec.copy(pending = false); dirty += id }
        }
        afterBatch(docs.end(), reloadAgain = false)
    }

    private suspend fun afterBatch(b: AppliedBatch, reloadAgain: Boolean = true, onGuides: () -> Unit = {}) {
        for (id in b.reload) runCatching { local.reloadPlaylist(id) }
        onGuides()
        if (b.guides || b.reload.isNotEmpty()) runCatching { local.loadGuides() }
        if (b.remindersChanged) runCatching { local.remindersChanged() }
        // Channel choices wait for their playlist's channels: those just loaded can take them now.
        if (reloadAgain && b.reload.isNotEmpty()) retryHeld()
    }

    /** A document from the server: applied here, or (when this TV changed it too) decided per collection. */
    private suspend fun take(item: RemoteDoc, now: LocalDocs, fromPush: Boolean) {
        val id = item.id
        val rec = record[id]
        if (!fromPush && rec != null && item.version <= rec.version) return // already seen (often this TV's own write)
        if (boxes != null && id == boxes.docId) {
            // This box's own document, newer than what it last saw: merged per key against the base (only the account
            // changed it, or both did: the account's value); keys only changed here go out next, see [boxChanges].
            val theirs = if (item.deleted) null else item.value as? JSONObject
            boxes.apply(theirs, boxBase)
            remember(id, item.version, item.value, item.deleted, pending = false)
            setBoxBase(theirs)
            return
        }
        if (id.collection !in AccountDocs.COLLECTIONS) {
            // A newer app's data: kept as it is on the server, never applied or sent back.
            remember(id, item.version, item.value, item.deleted, pending = false)
            return
        }
        val mine = now.docs[id]
        if (!changedHere(id, now, rec)) return applyRemote(item)
        when (val d = resolve(id, mine?.let { overlay(rec?.raw, it) }, item)) {
            Decision.Remote -> applyRemote(item)
            // This TV's version goes out next, on top of the server's.
            Decision.Local -> remember(id, item.version, item.value, item.deleted, pending = false)
            is Decision.Merged -> { docs.apply(id, d.value); remember(id, item.version, item.value, item.deleted, pending = false) }
        }
    }

    private suspend fun applyRemote(item: RemoteDoc) {
        val held = docs.apply(item.id, if (item.deleted) null else item.value) == AccountDocs.Applied.HELD
        remember(item.id, item.version, item.value, item.deleted, pending = held && !item.deleted)
    }

    private fun changedHere(id: DocId, now: LocalDocs, rec: AccountDocEntity?): Boolean {
        val v = now.docs[id]
        if (rec == null || rec.deleted) return v != null
        if (rec.pending) return false
        if (v == null) return !now.unreadable(id)
        return hash(overlay(rec.raw, v)) != rec.hash
    }

    private sealed interface Decision {
        data object Remote : Decision
        data object Local : Decision
        data class Merged(val value: Any) : Decision
    }

    /**
     * Both this TV and the server changed [id]. Sets: removed on one side and changed on the other keeps it; recent
     * channels keep the latest time and the longest watch; film progress the latest update. Otherwise, and for
     * settings and playlists, the server's copy wins.
     */
    private fun resolve(id: DocId, mine: Any?, item: RemoteDoc): Decision {
        val theirs = if (item.deleted) null else item.value
        if (id.collection in AccountDocs.SETS) {
            if (mine != null && theirs == null) return Decision.Local
            if (mine == null && theirs != null) return Decision.Remote
        }
        if (mine is JSONObject && theirs is JSONObject) when (id.collection) {
            AccountDocs.HISTORY -> {
                val merged = JSONObject(theirs.toString())
                merged.put("lastWatchedAt", maxOf(mine.optLong("lastWatchedAt"), theirs.optLong("lastWatchedAt")))
                merged.put("totalWatchSec", maxOf(mine.optLong("totalWatchSec"), theirs.optLong("totalWatchSec")))
                return Decision.Merged(merged)
            }
            AccountDocs.WATCH_PROGRESS -> return if (mine.optLong("updatedAt") > theirs.optLong("updatedAt")) Decision.Local else Decision.Remote
        }
        return Decision.Remote
    }

    /** What to send: additions, edits and removals against the record, each with the version it was based on. */
    private fun changes(now: LocalDocs, skip: Set<DocId>): List<Change> {
        val out = ArrayList<Change>()
        for ((id, v) in now.docs) {
            if (id in skip) continue
            val rec = record[id]
            val value = overlay(rec?.raw, v)
            if (rec == null || rec.deleted) out += Change(id, value, false, rec?.version ?: 0)
            else if (!rec.pending && hash(value) != rec.hash) out += Change(id, value, false, rec.version)
        }
        for ((id, rec) in record) {
            if (rec.deleted || rec.pending || id in skip || id.collection !in AccountDocs.COLLECTIONS) continue
            // Gone with what it belongs to: removed later, in batches, by [cleanUp].
            if (id !in now.docs && !now.unreadable(id) && !follows(id, rec, now)) out += Change(id, null, true, rec.version)
        }
        return out
    }

    /**
     * The documents [id] belongs to (its profile, its playlist, its own group); it means nothing without them. A row
     * of the "-" owner has none: it belongs to the TV without profiles, see [follows].
     */
    private fun parents(id: DocId, rec: AccountDocEntity?): List<DocId> {
        val parts = id.key.split(AccountDocs.US)
        fun playlist(uuid: String?) = uuid?.takeIf { it.isNotEmpty() }?.let { DocId(AccountDocs.PLAYLISTS, it) }
        return when (id.collection) {
            in AccountDocs.PER_PROFILE -> listOfNotNull(
                parts[0].takeIf { it != AccountDocs.NO_PROFILE }?.let { DocId(AccountDocs.PROFILES, it) }, playlist(parts.getOrNull(1)),
            )
            AccountDocs.TITLE_PREFS, AccountDocs.GROUP_PREFS, AccountDocs.CHANNEL_CHOICES, AccountDocs.REMINDERS -> listOfNotNull(playlist(parts[0]))
            AccountDocs.CUSTOM_GROUPS -> listOfNotNull(playlist((value(rec?.raw) as? JSONObject)?.optString("playlist")))
            AccountDocs.CUSTOM_GROUP_MEMBERS -> listOf(DocId(AccountDocs.CUSTOM_GROUPS, parts[0]))
            AccountDocs.LOCKED_PROFILES -> listOf(DocId(AccountDocs.PROFILES, id.key))
            AccountDocs.LOCKED_CHANNELS, AccountDocs.LOCKED_GROUPS ->
                listOfNotNull(id.key.indexOfFirst { it == ':' || it == '|' || it == '#' }.takeIf { it > 0 }?.let { playlist(id.key.substring(0, it)) })
            else -> emptyList()
        }
    }

    /**
     * [id] is gone here only because what it belongs to went: its playlist, profile or own group was removed, or
     * profiles were turned on and the rows of "-" (no profile) now belong to the profile watching, under its key.
     */
    private fun follows(id: DocId, rec: AccountDocEntity?, now: LocalDocs): Boolean {
        if (id.collection in AccountDocs.PER_PROFILE && id.key.substringBefore(AccountDocs.US) == AccountDocs.NO_PROFILE &&
            now.watching != AccountDocs.NO_PROFILE) return true
        return parents(id, rec).any { it !in now.docs }
    }

    /**
     * Removes on the account what followed a removal made on purpose: the documents of a removed playlist, profile or
     * own group once that removal is on the account, and the "-" rows once the profile they moved to is there. Per
     * collection, at most half of its live documents per pass (fewer than 20: all of them), so the server's mass-delete
     * guard never has to be confirmed: one deliberate removal goes out as several small ones over the next passes.
     * Other TVs drop those rows when the playlist or profile removal reaches them, and also help clean up.
     */
    private suspend fun cleanUp(now: LocalDocs) {
        fun gone(p: DocId) = p !in now.docs && record[p]?.deleted != false
        // The "-" rows moved: only once the profile they moved to is on the account (their new documents went first).
        val moved = now.watching != AccountDocs.NO_PROFILE && record[DocId(AccountDocs.PROFILES, now.watching)]?.deleted == false
        val due = record.filter { (id, rec) ->
            !rec.deleted && id.collection in AccountDocs.COLLECTIONS && id !in now.docs && follows(id, rec, now) &&
                ((moved && id.collection in AccountDocs.PER_PROFILE && id.key.substringBefore(AccountDocs.US) == AccountDocs.NO_PROFILE) ||
                    parents(id, rec).any(::gone))
        }
        if (due.isEmpty()) return
        val batch = ArrayList<Change>()
        for ((collection, items) in due.entries.groupBy { it.key.collection }) {
            val live = record.count { (id, rec) -> id.collection == collection && !rec.deleted }
            val allowed = if (live < MASS_DELETE_MIN_LIVE) items.size else live / 2
            for ((id, rec) in items.sortedBy { it.key.key }.take(allowed)) batch += Change(id, null, true, rec.version)
        }
        val chunk = batch.take(CHUNK)
        val results = api.push(chunk)
        docs.begin()
        for ((c, r) in chunk.zip(results)) when (r) {
            is PushResult.Ok -> remember(c.id, r.version, null, true, pending = false)
            is PushResult.Conflict -> if (r.item != null) take(r.item, now, fromPush = true) else { record.remove(c.id); dirty += c.id }
            // Someone else removed some meanwhile, so this batch was more than half: smaller again next pass.
            is PushResult.Refused -> Unit
        }
        afterBatch(docs.end())
        save(null)
    }

    private fun remember(id: DocId, version: Long, value: Any?, deleted: Boolean, pending: Boolean) {
        val v = if (deleted) null else value
        record[id] = AccountDocEntity(id.collection, id.key, version, hash(v), v?.let { JSONObject().put("v", it).toString() }, deleted, pending)
        dirty += id
    }

    /** The base becomes the `settings` map of [doc], the version just written or applied (none: no base). */
    private fun setBoxBase(doc: JSONObject?) {
        boxBase = doc?.optJSONObject("settings")?.let { JSONObject(it.toString()) }
        boxBaseDirty = true
    }

    private suspend fun save(cursor: Long?) {
        val dao = db.account()
        val rows = dirty.mapNotNull { record[it] }
        val gone = dirty.filter { it !in record }
        db.withTransaction {
            if (rows.isNotEmpty()) dao.put(rows)
            for (id in gone) dao.remove(id.collection, id.key)
            cursor?.let { dao.putMeta(AccountMetaEntity(CURSOR, it.toString())) }
            if (boxBaseDirty) boxBase.let { b -> if (b == null) dao.removeMeta(BOX_BASE) else dao.putMeta(AccountMetaEntity(BOX_BASE, b.toString())) }
        }
        dirty.clear()
        boxBaseDirty = false
    }

    companion object {
        private const val ACCOUNT = "account"
        private const val CURSOR = "cursor"
        private const val BOX_BASE = "box_base"
        private const val MAX_ROUNDS = 3
        private val FIRST = setOf(AccountDocs.PLAYLISTS, AccountDocs.GUIDE_SOURCES)
        private const val CHUNK = 500
        /** The server's mass-delete guard (API.md section 4): it judges collections with at least this many live documents. */
        private const val MASS_DELETE_MIN_LIVE = 20
        const val PERIOD_MS = 15 * 60_000L
        const val CHANGE_DELAY_MS = 10_000L

        /** Tables whose changes start a sync about 10 seconds later. */
        private val SYNCED_TABLES = arrayOf(
            "playlist", "epg_source", "favorite", "history", "watch_progress", "vod_mark", "title_pref", "group_pref", "custom_group",
            "custom_group_member", "channel", "profile",
        )

        fun value(raw: String?): Any? = raw?.let { JSONObject(it).opt("v") }?.takeUnless { it == JSONObject.NULL }

        fun hash(v: Any?): String =
            MessageDigest.getInstance("SHA-256").digest(SyncEngine.canonical(v).toByteArray(Charsets.UTF_8)).take(16).joinToString("") { "%02x".format(it) }

        /** [v] written over the document last seen ([raw]): fields this version doesn't know stay as the server had them. */
        fun overlay(raw: String?, v: Any): Any {
            if (v !is JSONObject) return v
            val base = value(raw) as? JSONObject ?: return v
            val out = JSONObject(base.toString())
            for (k in v.keys()) out.put(k, v.opt(k))
            return out
        }
    }
}
