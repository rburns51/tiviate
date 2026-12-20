package app.tiviate.data.backup

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.tiviate.AppGraph
import app.tiviate.BuildConfig
import app.tiviate.data.AppSettings
import app.tiviate.data.PhoneLink
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * What this device answers another one on the Wi-Fi (Settings → Sync). R10: a setup sent here is applied under [lock],
 * the one this device's own syncs hold, so the two never apply at once; "sync_id" names this install, so two devices of
 * the same model keep separate sync bases on the device that syncs with them.
 */
class LanAnswers(private val side: SyncSide, private val lock: Mutex, private val deviceId: () -> String) {
    suspend fun answer(fields: Map<String, String>): String = when (fields["action"]) {
        "sync_id" -> JSONObject().put("id", deviceId()).toString()
        "sync_get" -> side.snapshot()
        "sync_put" -> runCatching { lock.withLock { side.apply(fields["data"].orEmpty()) } }
            .fold({ """{"ok":true}""" }, { JSONObject().put("ok", false).put("error", it.message.orEmpty()).toString() })
        else -> "{}"
    }
}

/** Sync between devices (Settings → Sync): the store the settings name, this device's side, and automatic syncs. */
class DeviceSyncManager(private val graph: AppGraph, private val context: Context) {
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private val _lastProblem = MutableStateFlow<Pair<SyncProblem, String>?>(null)
    /** Why the last sync failed (and the error's text), or null after one that worked (GitHub #92). */
    val lastProblem: StateFlow<Pair<SyncProblem, String>?> = _lastProblem
    private val _lastNote = MutableStateFlow<String?>(null)
    /** One line about the last sync (what it left out, or why it asks), or null ([SyncEngine.note]). */
    val lastNote: StateFlow<String?> = _lastNote
    private val lock = Mutex()
    @Volatile private var lastAutoAt = 0L

    val side = object : SyncSide {
        private fun backup() = Backup(graph.db, graph.settings, BuildConfig.VERSION_NAME, graph.channelChoices)
        override suspend fun snapshot() = backup().snapshot()
        override suspend fun apply(json: String) {
            var reloaded = false
            backup().applySync(json) { id -> graph.playlists.syncChannels(id); reloaded = true }
            // The other device's playlists replaced these, guide included: it loads again too, as after a restore
            // (Reddit, n8th8n: after a sync the channels had no programmes until "Update guide now").
            if (reloaded) graph.playlists.loadGuidesAndLibraries()
            // The synced reminders are only settings so far: schedule them, and cancel the ones removed there.
            // A failure here leaves the applied sync as it is.
            runCatching { app.tiviate.data.Reminders.reschedule(context, graph.settings.settings.first()) }
        }
        override suspend fun isEmpty() = graph.db.playlists().all().isEmpty()
    }

    private val bases = object : SyncBases {
        private suspend fun map() = graph.settings.settings.first().syncBases?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        override suspend fun get(storeId: String): Pair<String?, String?> =
            map().optJSONArray(storeId)?.let { it.optString(0).ifEmpty { null } to it.optString(1).ifEmpty { null } } ?: (null to null)
        override suspend fun set(storeId: String, local: String?, remote: String?) {
            val m = map().put(storeId, JSONArray().put(local.orEmpty()).put(remote.orEmpty()))
            // R9: a full disk used to keep the old bases without a word; the sync now says it failed.
            if (!graph.settings.putRaw(mapOf(SYNC_BASES to m.toString()))) {
                throw java.io.IOException(app.tiviate.ui.t("This device could not save what it synced. Free some storage and sync again."))
            }
        }
    }

    /** The store the settings name; null for Wi-Fi (a device is picked each time) or when it isn't set up yet. */
    fun store(s: AppSettings): SyncStore? = when (s.syncMode) {
        "webdav" -> s.syncWebdavUrl?.takeIf { it.isNotBlank() }?.let { WebDavStore(graph.http, it, s.syncWebdavUser, s.syncWebdavPass) }
        "drive" -> if (s.syncDriveClientId.isNullOrBlank() || s.syncDriveClientSecret.isNullOrBlank() || s.syncDriveRefresh.isNullOrBlank()) null
            else DriveStore(graph.http, DriveAuth(graph.http, s.syncDriveClientId, s.syncDriveClientSecret), s.syncDriveRefresh)
        "folder" -> s.syncFolder?.let { FolderStore(context, Uri.parse(it)) }
        else -> null
    }

    suspend fun syncNow(direction: SyncDirection = SyncDirection.AUTO, store: SyncStore? = null): SyncResult = lock.withLock {
        val target = store ?: store(graph.settings.settings.first()) ?: return SyncResult.FAILED
        _running.value = true
        try {
            var problem: Throwable? = null
            val engine = SyncEngine(side, bases)
            val result = engine.sync(target, direction, onFailure = { problem = it })
            _lastNote.value = engine.note
            _lastProblem.value = problem?.let { syncProblem(it) to (it.message ?: it.javaClass.simpleName) }
            app.tiviate.data.EventLog.note("Sync", "${target.id.substringBefore(':')}: $result" + (problem?.let { " ($it)" } ?: ""))
            graph.settings.update { it.copy(syncLastAt = System.currentTimeMillis(), syncLastResult = result.name) }
            result
        } finally {
            _running.value = false
        }
    }

    /** On start and when the app leaves the screen: at most every few minutes, and never asks (CHOOSE waits for Settings). */
    fun auto() {
        val now = System.currentTimeMillis()
        if (now - lastAutoAt < AUTO_EVERY_MS) return
        lastAutoAt = now
        graph.appScope.launch {
            val s = graph.settings.settings.first()
            if (s.syncAuto && store(s) != null) syncNow()
        }
    }

    /** While Settings → Sync shows Wi-Fi: this device answers others on the network that know its code. */
    fun host(): LanHost = LanHost()

    /** This install's own id for other devices' sync bases (a random id kept in a small file; R10). */
    private val deviceId: String by lazy {
        val file = java.io.File(context.filesDir, "sync_device_id")
        runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: java.util.UUID.randomUUID().toString().also { id -> runCatching { file.writeText(id) } }
    }

    private val answers = LanAnswers(side, lock) { deviceId }

    inner class LanHost {
        private val link = PhoneLink(PhoneLink.Form.SYNC, onAsk = { fields -> runBlocking { answers.answer(fields) } }) { }
        private var registration: NsdManager.RegistrationListener? = null
        val code get() = link.code
        val name: String = android.os.Build.MODEL

        fun start(): Boolean {
            if (!link.start()) return false
            val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return true
            val info = NsdServiceInfo().apply { serviceName = name; serviceType = SERVICE_TYPE; port = link.port }
            registration = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {}
                override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {}
                override fun onServiceUnregistered(info: NsdServiceInfo) {}
                override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
            }.also { runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) } }
            return true
        }

        fun stop() {
            registration?.let { r -> runCatching { (context.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(r) } }
            registration = null
            link.stop()
        }
    }

    data class Peer(val name: String, val address: String)

    /** Other devices on the Wi-Fi showing Settings → Sync (their names and addresses), as they are found. */
    @Suppress("DEPRECATION")
    fun peers(ownName: String): Flow<List<Peer>> = callbackFlow {
        val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        if (nsd == null) { trySend(emptyList()); awaitClose { }; return@callbackFlow }
        val found = LinkedHashMap<String, Peer>()
        val resolving = Mutex()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {}
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) { found.remove(info.serviceName); trySend(found.values.toList()) }
            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName == ownName) return
                // One resolve at a time (Android refuses a second while one runs).
                graph.appScope.launch {
                    resolving.withLock {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { done ->
                            nsd.resolveService(info, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(i: NsdServiceInfo, error: Int) { if (done.isActive) done.resumeWith(Result.success(Unit)) }
                                override fun onServiceResolved(i: NsdServiceInfo) {
                                    val addresses = if (android.os.Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
                                    val url = peerUrl(addresses, i.port)
                                    if (url != null) { found[i.serviceName] = Peer(i.serviceName, url); trySend(found.values.toList()) }
                                    if (done.isActive) done.resumeWith(Result.success(Unit))
                                }
                            })
                        }
                    }
                }
            }
        }
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
        trySend(emptyList())
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    companion object {
        /**
         * The other device's address for a request: IPv4 when it has one, else IPv6 in brackets (GitHub #92: an
         * IPv6 address gave "http://fe80::1%wlan0:8723", which no request can use, so every sync failed).
         */
        fun peerUrl(addresses: List<java.net.InetAddress>, port: Int): String? {
            val address = addresses.firstOrNull { it is java.net.Inet4Address } ?: addresses.firstOrNull() ?: return null
            val host = address.hostAddress?.substringBefore('%') ?: return null
            return if (address is java.net.Inet6Address) "http://[$host]:$port" else "http://$host:$port"
        }

        const val SERVICE_TYPE = "_tiviate-sync._tcp"
        private const val SYNC_BASES = "sync_bases"
        private const val AUTO_EVERY_MS = 5 * 60_000L
    }
}
