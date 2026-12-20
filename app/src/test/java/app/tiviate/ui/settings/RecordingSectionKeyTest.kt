package app.tiviate.ui.settings

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** Sedate TV (ui-fix): the Settings section "Recording" has its own key, as a noun, in every language. */
@RunWith(AndroidJUnit4::class) // org.json needs Robolectric
class RecordingSectionKeyTest {

    private val files = File("src/main/assets/i18n").listFiles { f -> f.name.endsWith(".json") && f.name != "en-US.json" }!!.toList()

    @Test
    fun everyLanguageNamesTheSection() {
        assertEquals(40, files.size)
        for (f in files) {
            val json = JSONObject(f.readText())
            val label = json.optString(RECORDING_SECTION_KEY)
            assertTrue("${f.name}: has the key", label.isNotBlank())
            assertFalse("${f.name}: no em dash", label.contains('\u2014'))
            assertTrue("${f.name}: a short noun", label.length <= 20)
        }
    }

    @Test
    fun theFilesKeepTheirWindowsLineEndings() {
        for (f in files) {
            val text = f.readText()
            assertTrue(f.name, text.endsWith("\"\r\n}\r\n"))
            assertEquals(f.name, text.count { it == '\n' }, text.split("\r\n").size - 1)
        }
    }

    @Test
    fun withNoTranslationTheSectionReadsRecording() {
        // In unit tests no language is loaded: the key falls back to the plain English name.
        assertEquals("Recording", sectionLabel(RECORDING_SECTION_KEY, "Recording"))
    }
}
