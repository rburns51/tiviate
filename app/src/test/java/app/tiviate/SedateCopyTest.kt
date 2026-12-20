package app.tiviate

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.ui.I18n
import java.io.File
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV's own English wording (the "en" block of src/sedate/assets/sedate-i18n.json): each entry rewords a text the
 * code still asks for by its original English, so every other language keeps that text's translation.
 */
@RunWith(AndroidJUnit4::class) // org.json needs Robolectric
class SedateCopyTest {

    private val json = File("src/sedate/assets/${SedateText.ASSET}").readText()
    private val english = SedateText.parse(json, "en")
    private val site = Regex("""^(.*) @@([a-z_]+)$""", RegexOption.DOT_MATCHES_ALL)
    private val placeholder = Regex("""%(?:\d+\$)?[sd]|%%""")

    private val code: String by lazy {
        (File("src/main/java").walk() + File("../core/src/main").walk()).filter { it.extension == "kt" }.joinToString("\n") { it.readText() }
    }

    private fun literal(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$") + "\""

    @After
    fun reset() = I18n.useTable("en", emptyMap())

    @Test
    fun everyEntryKeepsItsPlaceholdersAndHasNoEmDash() {
        assertTrue("found the wording", english.size > 350)
        for ((key, shown) in english) {
            val original = site.find(key)?.groupValues?.get(1) ?: key
            assertEquals(key, placeholder.findAll(original).map { it.value }.sorted().toList(), placeholder.findAll(shown).map { it.value }.sorted().toList())
            assertFalse(key, shown.contains('—'))
            assertFalse(key, shown.contains("Tiviat"))
            assertTrue(key, shown.isNotBlank())
        }
    }

    /** No entry is dead: the code still holds each original text, and asks for each place by name. */
    @Test
    fun everyEntryRewordsATextTheCodeAsksFor() {
        val missing = english.keys.filter { key ->
            val m = site.find(key)
            if (m == null) !code.contains(literal(key))
            else !code.contains(literal(m.groupValues[1]) + ", \"" + m.groupValues[2] + "\"")
        }
        assertEquals(missing.joinToString("\n"), 0, missing.size)
    }

    @Test
    fun otherLanguagesKeepTheirTranslations() {
        val german = JSONObject(File("src/main/assets/i18n/de.json").readText())
        val own = SedateText.parse(json, "de")
        for (key in english.keys) assertNull(key, own[key])
        assertTrue(german.has("Way to sync"))
        assertEquals("the American English file adds to Sedate's English", english, SedateText.parse(json, "en-US").filterKeys { it in english })
    }

    @Test
    fun aPlaceWithItsOwnWordingLeavesTheSameTextAloneElsewhere() {
        I18n.useTable("en", english)
        assertEquals("Done (3 selected)", app.tiviate.ui.tfs("Done (%d chosen)", "countries", 3))
        assertEquals("Done (3 chosen)", app.tiviate.ui.tf("Done (%d chosen)", 3))
        assertEquals("Sync method", app.tiviate.ui.t("Way to sync"))
        // No table (Tiviate's own build, or a language without the entry): the place reads like everywhere else.
        I18n.useTable("en", emptyMap())
        assertEquals("Done (3 chosen)", app.tiviate.ui.tfs("Done (%d chosen)", "countries", 3))
        assertEquals("Way to sync", app.tiviate.ui.t("Way to sync"))
    }
}
