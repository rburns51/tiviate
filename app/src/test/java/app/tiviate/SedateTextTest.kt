package app.tiviate

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sedate TV (gradle -Psedate) names itself everywhere, in every language, except in the sentences about the original
 * project. Unit tests build without -Psedate, so the Sedate path is walked through [SedateText] directly, with the
 * same tables a Sedate build loads (each language file plus src/sedate/assets/sedate-i18n.json).
 */
@RunWith(AndroidJUnit4::class) // org.json needs Robolectric
class SedateTextTest {

    private val languages: Map<String, Map<String, String>> =
        File("src/main/assets/i18n").listFiles { f -> f.name.endsWith(".json") }!!.associate { f ->
            val obj = JSONObject(f.readText())
            f.name.removeSuffix(".json") to obj.keys().asSequence().associateWith { obj.getString(it) }
        }

    private val sedateJson = File("src/sedate/assets/${SedateText.ASSET}").readText()

    /** What a Sedate build's t() shows for [english] in [tag] (I18n.load, then branded). */
    private fun sedateT(english: String, tag: String): String {
        val table = (languages[tag] ?: emptyMap()) + SedateText.parse(sedateJson, tag)
        return SedateText.brand(table[english] ?: english, english, tag)
    }

    /** Every English text the app looks up: the language files' keys and every t("…") / tf("…") in the code. */
    private val englishTexts: Set<String> by lazy {
        val call = Regex("""\btf?\("((?:[^"\\]|\\.)*)"""")
        val inCode = File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f ->
            call.findAll(f.readText()).map { it.groupValues[1].replace("\\\"", "\"").replace("\\$", "$").replace("\\n", "\n") }
        }
        languages.values.flatMap { it.keys }.toSet() + inCode + SedateText.KEEP_TIVIATE
    }

    @Test
    fun noTiviateLeftInAnyLanguageOutsideTheCredits() {
        assertTrue("found the language files", languages.size >= 40)
        assertTrue("found the texts", englishTexts.size > 1000)
        val named = englishTexts.filter { it.contains("Tiviate") }
        assertTrue("texts that name the app", named.size >= 30)
        val stray = mutableListOf<String>()
        for (tag in languages.keys + "en") for (english in englishTexts) {
            if (english in SedateText.KEEP_TIVIATE) continue
            val shown = sedateT(english, tag)
            if (shown.contains("Tiviat")) stray += "$tag: $shown"
        }
        assertEquals(stray.joinToString("\n"), 0, stray.size)
        assertEquals("Welcome to Sedate TV", sedateT("Welcome to Tiviate", "en"))
        assertEquals("Exit Sedate TV", sedateT("Exit Tiviate", "en"))
    }

    @Test
    fun theCreditsKeepTiviatesName() {
        assertTrue(SedateText.CREDIT in SedateText.KEEP_TIVIATE)
        assertTrue(SedateText.SUPPORT in SedateText.KEEP_TIVIATE)
        assertTrue(SedateText.SUPPORT_CAPTION in SedateText.KEEP_TIVIATE)
        assertEquals("Sedate TV is a fork of Tiviate by Amit Kumar, used under GPL-3.0.", String.format(sedateT(SedateText.CREDIT, "en"), "Amit Kumar"))
        assertEquals("Support Tiviate's developer", sedateT(SedateText.SUPPORT, "en"))
        for (tag in languages.keys + "en") for (english in SedateText.KEEP_TIVIATE) {
            assertTrue("$tag: $english", sedateT(english, tag).contains("Tiviate"))
        }
    }

    /** Sedate TV's own texts are translated in every language, with their placeholder, and name both apps where English does. */
    @Test
    fun sedatesOwnTextsAreInEveryLanguage() {
        for (tag in languages.keys) {
            if (tag == "en-US") continue
            val own = SedateText.parse(sedateJson, tag)
            for (english in SedateText.KEEP_TIVIATE) {
                val shown = own[english]
                assertTrue("$tag: $english", !shown.isNullOrBlank() && shown != english)
                assertEquals("$tag: $english", english.split("%s").size, shown!!.split("%s").size)
                assertFalse("$tag: no em dash", shown.contains('—'))
                if (english.contains("Sedate TV")) assertTrue("$tag: $shown", shown.contains("Sedate TV"))
                assertTrue("$tag: $shown", String.format(shown, "Amit Kumar").contains("Tiviate"))
            }
        }
        // English has no language file: its block is Sedate TV's own English wording (SedateCopyTest).
        assertEquals("only the files' languages, and English", languages.keys - "en-US" + "en", JSONObject(sedateJson).keys().asSequence().toSet())
    }

    /** Endings joined to the name follow it, written the way each language writes them after "TV". */
    @Test
    fun endingsJoinedToTheName() {
        assertEquals("Sedate TV's own folder", SedateText.brand("Tiviate's own folder", "x", "en"))
        assertEquals("Tervetuloa Sedate TV:hen", SedateText.brand("Tervetuloa Tiviateen", "x", "fi"))
        assertEquals("Sedate TV:n kansio, Sedate TV:stä", SedateText.brand("Tiviaten kansio, Tiviatesta", "x", "fi"))
        assertEquals("iz Sedate TV-a", SedateText.brand("iz Tiviatea", "x", "hr"))
        assertEquals("v Sedate TV-jevi mapi", SedateText.brand("v Tiviatovi mapi", "x", "sl"))
        assertEquals("Sedate TV'nin, Sedate TV'den", SedateText.brand("Tiviate'in, Tiviate'ten", "x", "tr"))
        assertEquals("Sedate TV-t, Sedate TV-ből", SedateText.brand("Tiviate-et, Tiviate-ből", "x", "hu"))
        assertEquals("Sedate TV-Protokoll, Sedate TVs Ordner", SedateText.brand("Tiviate-Protokoll, Tiviates Ordner", "x", "de"))
        assertEquals("Sedate TV:s mapp", SedateText.brand("Tiviates mapp", "x", "sv"))
        assertEquals("Sedate TVમાં", SedateText.brand("Tiviateમાં", "x", "gu"))
        assertEquals("Sedate TV-ის", SedateText.brand("Tiviate-ის", "x", "ka"))
    }

    /** Tiviate's own build (no -Psedate, as the unit and instrumented tests run): nothing changes. */
    @Test
    fun withoutTheSwitchEverythingIsTiviate() {
        assumeFalse("a Sedate build", BuildConfig.SEDATE)
        assertEquals("Tiviate", APP_NAME)
        assertEquals("Tiviate", DATA_NAME)
        assertEquals("Welcome to Tiviate", branded("Welcome to Tiviate"))
        assertEquals("Support Tiviate", app.tiviate.ui.t("Support Tiviate"))
        assertEquals("github.com/Amitk2108/tiviate", app.tiviate.ui.settings.PROJECT_URL)
        assertTrue(SedateText.translations(ApplicationProvider.getApplicationContext<Context>(), "de").isEmpty())
    }

    /** A Sedate build (unit tests run with -Psedate): the app's own name, its own texts loaded, its data name unchanged. */
    @Test
    fun withTheSwitchTheAppIsSedateTv() {
        assumeTrue("a Tiviate build", BuildConfig.SEDATE)
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Sedate TV", APP_NAME)
        assertEquals("Tiviate", DATA_NAME)
        assertEquals("github.com/rburns51/tiviate", app.tiviate.ui.settings.PROJECT_URL)
        try {
            app.tiviate.ui.I18n.use(context, "en")
            assertEquals("Welcome to Sedate TV", app.tiviate.ui.t("Welcome to Tiviate"))
            assertEquals("Support Tiviate's developer", app.tiviate.ui.t(SedateText.SUPPORT))
            app.tiviate.ui.I18n.use(context, "de")
            assertEquals("Willkommen bei Sedate TV", app.tiviate.ui.t("Welcome to Tiviate"))
            assertEquals("Tiviates Entwickler unterstützen", app.tiviate.ui.t(SedateText.SUPPORT))
        } finally {
            app.tiviate.ui.I18n.use(context, "en")
        }
    }
}
