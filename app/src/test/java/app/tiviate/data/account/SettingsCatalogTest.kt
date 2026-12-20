package app.tiviate.data.account

import androidx.datastore.preferences.core.Preferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.SettingsStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The settings catalog covers every stored setting, so a setting added later cannot be forgotten. */
@RunWith(AndroidJUnit4::class)
class SettingsCatalogTest {
    /** Every preferences key SettingsStore declares, found by reflection (not through its own list). */
    private fun declaredKeys(): Set<String> = SettingsStore::class.java.declaredFields
        .filter { Preferences.Key::class.java.isAssignableFrom(it.type) }
        .map { f -> f.isAccessible = true; (f.get(null) as Preferences.Key<*>).name }
        .toSet()

    @Test
    fun everyDeclaredKeyIsRegisteredWithItsType() {
        val declared = declaredKeys()
        assertTrue("found the keys by reflection", declared.size > 150)
        val missing = declared - SettingsStore.keyTypes.keys
        assertTrue("declare new keys with bool(), int(), long(), string() or stringSet(): $missing", missing.isEmpty())
    }

    @Test
    fun everyStoredKeyHasExactlyOneCatalogEntry() {
        val stored = declaredKeys().filterNot { BoxSettings.neverStored(it) }.toSet()
        val noEntry = stored - CATALOG_TABLE.keys
        assertTrue("add these settings to SettingsCatalogTable.kt (group, label, hint, range, restart, copy): $noEntry", noEntry.isEmpty())
        val extra = CATALOG_TABLE.keys - stored
        assertTrue("catalog entries for keys that are not stored: $extra", extra.isEmpty())
        val catalog = SettingsCatalog.build(97, "0.9.7").getJSONArray("settings")
        val keys = (0 until catalog.length()).map { catalog.getJSONObject(it).getString("key") }
        assertEquals(stored, keys.toSet())
        assertEquals("each key once", keys.size, keys.toSet().size)
    }

    @Test
    fun theCatalogStaysUnderTheServersValueLimit() {
        val size = SettingsCatalog.build(97, "0.9.7").toString().toByteArray(Charsets.UTF_8).size
        assertTrue("catalog is $size bytes", size < 256 * 1024)
    }

    @Test
    fun entriesFollowTheContract() {
        val catalog = SettingsCatalog.build(97, "0.9.7")
        val list = catalog.getJSONArray("settings")
        val types = setOf("bool", "int", "float", "string", "enum", "json")
        for (i in 0 until list.length()) {
            val e = list.getJSONObject(i)
            val key = e.getString("key")
            assertTrue(key, e.getString("scope") == (if (SettingsStore.shared(key)) "shared" else "box"))
            assertTrue(key, e.getString("type") in types)
            assertTrue(key, e.getString("restart") in setOf("none", "channel", "app"))
            assertTrue(key, e.getString("group").isNotBlank() && e.getString("label").isNotBlank())
            if (e.getString("type") == "enum") assertTrue(key, e.getJSONArray("options").length() > 0)
            assertFalse(key, (e.getString("label") + e.getString("hint")).contains('\u2014'))
        }
        val byKey = (0 until list.length()).associate { list.getJSONObject(it).let { e -> e.getString("key") to e } }
        val buffer = byKey.getValue("buffer_preset")
        assertEquals("box", buffer.getString("scope"))
        assertEquals("enum", buffer.getString("type"))
        assertEquals(JSONObject().put("t", "s").put("v", "MEDIUM").toString(), buffer.getJSONObject("default").toString())
        assertEquals("shared", byKey.getValue("font_size").getString("scope"))
        assertEquals("bool", byKey.getValue("show_clock").getString("type"))
        assertFalse(byKey.getValue("recording_folder").getBoolean("copy"))
        // Optional: CATALOG_DUMP=/some/folder writes the catalog there to look at.
        System.getenv("CATALOG_DUMP")?.let { java.io.File(it, "catalog.json").writeText(catalog.toString(2)) }
    }
}
