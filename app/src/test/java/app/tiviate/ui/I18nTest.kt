package app.tiviate.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class I18nTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun backToEnglish() = I18n.use(context, "en")

    /** A device in Portuguese gets European Portuguese, except in Brazil (pull request #11). */
    @Test
    fun portugueseOutsideBrazilIsEuropeanPortuguese() {
        assertEquals("pt-PT", I18n.tagFor(Locale("pt", "PT")))
        assertEquals("pt-PT", I18n.tagFor(Locale("pt")))
        assertEquals("pt-BR", I18n.tagFor(Locale("pt", "BR")))
        assertEquals("de", I18n.tagFor(Locale.GERMANY))
    }

    /** Reddit (LAUNCHdano): American English says "program"; other English devices keep "programme". */
    @Test
    fun americanEnglishSaysProgram() {
        assertEquals("en-US", I18n.tagFor(Locale.US))
        assertEquals("en", I18n.tagFor(Locale.UK))
        I18n.use(context, "en-US")
        assertEquals("No program information", t("No programme information"))
        assertEquals("Favorites", t("Favorites"))
        I18n.use(context, "en")
        // Sedate TV has one reviewed English wording for every English device (Robert, 19 Dec 2026); Tiviate keeps "programme".
        assertEquals(if (app.tiviate.BuildConfig.SEDATE) "No program information" else "No programme information", t("No programme information"))
    }

    @Test
    fun upmixHasALabelAndAnExplanationInEveryNonEnglishLanguage() {
        val label = "Upmix stereo to 5.1"
        val help = "Requires 5.1 PCM output. Passthrough skips the effect. Tunneling is suspended while upmix is on."
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            assertTrue(tag, t(label) != label && t(label).contains("5.1"))
            assertTrue(tag, t(help) != help && t(help).contains("PCM"))
        }
    }

    /** "Update now" says what changed (r/Tiviate, 18 Dec 2026): every language has the lines, with the same placeholders (in any order). */
    @Test
    fun updateSummaryIsTranslatedWithItsPlaceholdersInEveryLanguage() {
        val lines = listOf(
            "Updated %1\$s: %2\$d channels in %3\$d groups",
            "New groups: %s",
            "%1\$d channels added, %2\$d removed",
            "Nothing changed at the provider since the last update.",
        )
        fun placeholders(s: String) = Regex("""%(\d\$)?[sd]""").findAll(s).map { it.value }.sorted().toList()
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            for (line in lines) {
                assertTrue("$tag: $line", t(line) != line)
                assertEquals("$tag: $line", placeholders(line), placeholders(t(line)))
            }
            // tf falls back to English when a translation does not format: this one must format.
            assertTrue(tag, tf("Updated %1\$s: %2\$d channels in %3\$d groups", "10:00:05", 4, 3) != "Updated 10:00:05: 4 channels in 3 groups")
        }
    }

    /** Record at a time: every word of the dialog is translated, with its times kept. */
    @Test
    fun recordAtATimeIsTranslatedInEveryNonEnglishLanguage() {
        val texts = listOf("Record at a time", "Day", "Hour", "Minute", "Length", "Record %s – %s", "Record now until %s", "Record for")
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            for (text in texts) {
                // "Minute" is the same word in German and French.
                assertTrue("$tag: $text", t(text) != text || text == "Minute" && tag in setOf("de", "fr"))
                assertEquals("$tag: $text", text.split("%s").size, t(text).split("%s").size)
            }
        }
    }

    /** Discussion 151: Radar's "Favorites only" and its empty messages are translated in every other language. */
    @Test
    fun radarFavoritesOnlyIsTranslatedEverywhere() {
        val texts = listOf(
            "Favorites only",
            "You have no favorite channels yet.",
            "Nothing on your favorite channels starts around now. Turn off Favorites only to see every channel.",
        )
        for ((tag, _) in I18n.LANGUAGES) {
            if (tag == "en" || tag == "en-US") continue
            I18n.use(context, tag)
            for (text in texts) assertTrue("$tag: $text", t(text) != text && t(text).isNotBlank())
            // The message names the switch as the switch itself is called.
            assertTrue(tag, t(texts[2]).contains(t(texts[0])))
        }
    }

    @Test
    fun europeanPortugueseIsOfferedAndLoads() {
        assertTrue(I18n.LANGUAGES.any { it.first == "pt-PT" })
        I18n.use(context, "pt-PT")
        assertEquals("Prima Voltar novamente para sair", t("Press Back again to exit"))
    }
}
