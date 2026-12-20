package app.tiviate.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (ui-fix): the options bar reopens on the last list used, never on a button that starts or stops something. */
class OptionFocusTest {

    @Test
    fun aListOrChoiceIsRemembered() {
        for (tag in listOf("option_channels", "option_audio", "option_subtitles", "option_display", "option_zoom", "option_quality", "option_sleep", "option_channel")) {
            assertEquals(tag, OptionFocus.restore(tag))
        }
    }

    @Test
    fun recordAndOtherStartOrStopButtonsFallBackToPause() {
        for (tag in listOf("option_record", "option_pip", "option_multiview", "option_reload", "option_favorite", "option_stats", "option_previous", "option_recent_1", "option_screen_off", "option_exit")) {
            assertEquals(tag, "option_playpause", OptionFocus.restore(tag))
        }
    }

    @Test
    fun nothingRememberedOpensOnPause() {
        assertEquals("option_playpause", OptionFocus.restore(null))
        assertEquals("option_playpause", OptionFocus.restore("option_playpause"))
    }
}
