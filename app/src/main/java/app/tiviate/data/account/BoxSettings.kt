package app.tiviate.data.account

import app.tiviate.data.SettingsStore
import app.tiviate.data.backup.Backup
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * This physical box, as the account knows it (the server repo's docs/BOX_SETTINGS.md). [id] stays the same after
 * signing out and in again and after a reinstall: see [idFor].
 */
class BoxIdentity(val id: String, val name: String, val model: String, val appVersion: String, val versionCode: Int) {
    companion object {
        /** The lowercase hex SHA-256 of "sedate-box:" + ANDROID_ID, first 24 characters. */
        fun idFor(androidId: String): String =
            MessageDigest.getInstance("SHA-256").digest("sedate-box:$androidId".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }.take(24)

        /** This box: its ANDROID_ID, the name the owner gave the TV (else its model), and this app's version. */
        fun of(context: android.content.Context): BoxIdentity {
            val cr = context.contentResolver
            val androidId = runCatching { android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ANDROID_ID) }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: fallbackId(context)
            val name = runCatching { android.provider.Settings.Global.getString(cr, "device_name") }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: android.os.Build.MODEL.orEmpty()
            return BoxIdentity(idFor(androidId), name, android.os.Build.MODEL.orEmpty(), app.tiviate.BuildConfig.VERSION_NAME, app.tiviate.BuildConfig.VERSION_CODE)
        }

        /** A box that reports no ANDROID_ID: a random id kept in the app's files, so two such boxes never share a document. */
        private fun fallbackId(context: android.content.Context): String {
            val f = java.io.File(context.filesDir, "box_id")
            runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
            return java.util.UUID.randomUUID().toString().also { runCatching { f.writeText(it) } }
        }
    }
}

/**
 * This box's own settings on the account: the `box_settings` document under its id, holding every setting that is
 * not shared except the never-stored ones. Builds the document this box would write and applies a newer copy of it.
 * Other boxes' documents are never read here.
 */
internal class BoxSettings(private val settings: SettingsStore, val box: BoxIdentity) {
    val docId = DocId(BOX_SETTINGS, box.id)
    val catalogId = DocId(SETTINGS_CATALOG, "v" + box.versionCode)

    /** This box's settings now, encoded as the settings collection encodes them (a set's members in order). */
    suspend fun local(): Map<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        for ((k, v) in settings.exportRaw()) if (boxKey(k)) encode(v)?.let { out[k] = it }
        return out
    }

    /**
     * The document this box writes, given the account's copy [server] (null: none): its local settings over the
     * account's keys this version does not know, which stay untouched. Never-stored keys never go in.
     */
    fun desired(local: Map<String, JSONObject>, server: JSONObject?, deviceId: String, now: Long): JSONObject {
        val out = JSONObject()
        server?.optJSONObject("settings")?.let { s -> for (k in s.keys()) if (k !in SettingsStore.keyTypes && !neverStored(k)) out.put(k, s.opt(k)) }
        for ((k, v) in local) out.put(k, v)
        val about = JSONObject().put("name", box.name).put("model", box.model).put("app_version", box.appVersion)
            .put("version_code", box.versionCode).put("device_id", deviceId).put("seen_at", now)
        // Fields of "box" a newer manager or app added stay too.
        server?.optJSONObject("box")?.let { b -> for (k in b.keys()) if (!about.has(k)) about.put(k, b.opt(k)) }
        val doc = JSONObject()
        server?.let { s -> for (k in s.keys()) if (k != "box" && k != "settings") doc.put(k, s.opt(k)) }
        return doc.put("box", about).put("settings", out)
    }

    /** Whether [a] and [b] say the same, leaving out when the box was last seen (no write for that alone). */
    fun same(a: JSONObject, b: JSONObject): Boolean = AccountSync.hash(withoutSeen(a)) == AccountSync.hash(withoutSeen(b))

    /**
     * Applies the account's copy of this box's document, a three-way merge per key against [base] (the `settings`
     * map this box last wrote or applied): a known per-box setting is taken when the account's value differs from the
     * base (a key the base lacks counts as changed), also over a change made here, so when both changed the account
     * wins. A key only changed here stays and goes out at the next write. No base (first sign-in, reinstall): every
     * key the account holds is taken. One edit through the settings store (the screens and the player see it as a
     * local change); a value of the wrong type is left out. Returns the number of settings changed; throws when they
     * could not be saved.
     */
    suspend fun apply(doc: JSONObject?, base: JSONObject?): Int {
        val s = doc?.optJSONObject("settings") ?: return 0
        val raw = settings.exportRaw()
        val changes = HashMap<String, Any?>()
        for (k in s.keys()) {
            if (!boxKey(k)) continue
            val v = decode(k, s.optJSONObject(k) ?: continue) ?: continue
            if (base != null && base.optJSONObject(k)?.let { decode(k, it) } == v) continue // only this box changed it, or nobody
            if (raw[k] != v) changes[k] = v
        }
        if (changes.isNotEmpty() && !settings.putRaw(changes)) throw java.io.IOException("box settings not saved")
        return changes.size
    }

    private fun withoutSeen(o: JSONObject): JSONObject {
        val c = JSONObject(o.toString())
        c.optJSONObject("box")?.remove("seen_at")
        return c
    }

    companion object {
        const val BOX_SETTINGS = "box_settings"
        const val SETTINGS_CATALOG = "settings_catalog"

        /** Momentary state that stays on the box (on top of every "sync_" key, the secrets), and local row ids. */
        private val NEVER_STORED = setOf(
            "last_channel_key", "last_channel_playlist", "last_group", "recent_searches", "programme_history", "defaults_version", "skipped_update",
            "active_playlist", "active_profile", "last_update_check",
        )

        fun neverStored(key: String) = key.startsWith("sync_") || key in NEVER_STORED

        /** A setting kept in this box's document: one this version stores, not shared, not never-stored. */
        fun boxKey(key: String) = key in SettingsStore.keyTypes && !SettingsStore.shared(key) && !neverStored(key)

        /** A stored value as the settings collection encodes it, a set's members sorted (so the order never counts as a change). */
        fun encode(v: Any): JSONObject? {
            if (v is Set<*>) return JSONObject().put("t", "ss").put("v", JSONArray(v.map { it.toString() }.sorted()))
            return Backup.encodeSettings(mapOf("x" to v)).optJSONObject("x")
        }

        /** [o] as the value [key] is stored as here, or null when its type doesn't fit (a whole number fits int and long). */
        fun decode(key: String, o: JSONObject): Any? {
            val want = SettingsStore.keyTypes[key] ?: return null
            val v = runCatching { Backup.decodeSettings(JSONObject().put(key, o))[key] }.getOrNull() ?: return null
            return when (want) {
                "b" -> v as? Boolean
                "i" -> when (v) { is Int -> v; is Long -> v.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt(); else -> null }
                "l" -> when (v) { is Long -> v; is Int -> v.toLong(); else -> null }
                "s" -> v as? String
                "ss" -> (v as? Set<*>)?.map { it.toString() }?.toSet()
                else -> null
            }
        }
    }
}
