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
        assertEquals("No programme information", t("No programme information"))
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
