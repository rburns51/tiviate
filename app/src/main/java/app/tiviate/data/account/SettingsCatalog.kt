package app.tiviate.data.account

import app.tiviate.data.Labelled
import app.tiviate.data.SettingsStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `settings_catalog` document for this app version (the server repo's docs/BOX_SETTINGS.md): every stored setting
 * key, shared and per box, once. The key, scope, type and default come from the code (SettingsStore's declared keys,
 * its SHARED list and AppSettings()); group, label, hint, range, restart and copy from [CATALOG_TABLE].
 */
internal object SettingsCatalog {
    /** The keys the catalog lists, in the order SettingsStore declares them. */
    fun keys(): List<String> = SettingsStore.keyTypes.keys.filter { !BoxSettings.neverStored(it) }

    fun build(versionCode: Int, appVersion: String): JSONObject {
        val defaults = SettingsStore.defaultsRaw()
        val list = JSONArray()
        for (key in keys()) {
            val stored = SettingsStore.keyTypes.getValue(key)
            val meta = CATALOG_TABLE[key] ?: CatalogMeta("Other", key)
            val options = options(meta)
            val type = when {
                stored == "b" -> "bool"
                stored == "i" || stored == "l" -> "int"
                stored == "f" || stored == "d" -> "float"
                stored == "ss" || meta.json -> "json"
                options != null -> "enum"
                else -> "string"
            }
            list.put(
                JSONObject().put("key", key).put("scope", if (SettingsStore.shared(key)) "shared" else "box")
                    .put("group", meta.group).put("label", meta.label).put("type", type)
                    .put("options", if (type == "enum") options else JSONArray())
                    .put("min", meta.min ?: JSONObject.NULL).put("max", meta.max ?: JSONObject.NULL)
                    .put("default", defaults[key]?.let { BoxSettings.encode(it) } ?: JSONObject.NULL)
                    .put("restart", meta.restart).put("copy", meta.copy).put("hint", meta.hint),
            )
        }
        return JSONObject().put("version_code", versionCode).put("app_version", appVersion).put("settings", list)
    }

    private fun options(meta: CatalogMeta): JSONArray? {
        val entries = meta.enumEntries
        val pairs: List<Pair<String, String>> = when {
            entries != null -> entries.map { e -> e.name to (meta.optionLabels?.get(e.name) ?: (e as? Labelled)?.english ?: e.name) }
            meta.optionLabels != null -> meta.optionLabels.toList()
            else -> return null
        }
        return JSONArray().also { a -> for ((v, l) in pairs) a.put(JSONObject().put("value", v).put("label", l)) }
    }
}
