package app.tiviate

import app.tiviate.data.AppSettings
import app.tiviate.data.UiStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV starts in Minimalist (Classic is the switch); Tiviate starts in Classic, as before. */
class SedateLookTest {
    @Test
    fun eachBuildStartsInItsOwnStyle() {
        assertEquals(UiStyle.MINIMALIST, SedateLook.defaultUiStyle(sedate = true))
        assertEquals(UiStyle.CLASSIC, SedateLook.defaultUiStyle(sedate = false))
    }

    /** The app under test: a fresh install's settings (also the theme's before any are read) use its style. */
    @Test
    fun aFreshInstallUsesIt() {
        assertEquals(if (BuildConfig.SEDATE) UiStyle.MINIMALIST else UiStyle.CLASSIC, AppSettings().uiStyle)
    }
}
