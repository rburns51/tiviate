package app.tiviate.ui

import app.tiviate.data.AppSettings
import app.tiviate.data.UiStyle
import app.tiviate.ui.theme.ThemeState
import app.tiviate.ui.theme.Tokens
import app.tiviate.ui.theme.forcedUiStyle
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings → Appearance → Style: every screen asks [Tokens.minimal] which look to draw. */
class StyleTest {
    @After
    fun tearDown() {
        forcedUiStyle = null
        ThemeState.apply(AppSettings())
    }

    @Test
    fun classicIsTheLookUnlessMinimalistIsChosen() {
        ThemeState.apply(AppSettings())
        org.junit.Assert.assertEquals("the default (Sedate TV: Minimalist)", app.tiviate.BuildConfig.SEDATE, Tokens.minimal)
        ThemeState.apply(AppSettings(uiStyle = UiStyle.MINIMALIST))
        assertTrue("chosen", Tokens.minimal)
        ThemeState.apply(AppSettings(uiStyle = UiStyle.CLASSIC))
        assertFalse("and back", Tokens.minimal)
    }

    /** The instrumented tests can run in one style whatever is saved (style=minimalist). */
    @Test
    fun aTestRunCanForceTheStyle() {
        forcedUiStyle = UiStyle.MINIMALIST
        ThemeState.apply(AppSettings())
        assertTrue(Tokens.minimal)
    }
}
