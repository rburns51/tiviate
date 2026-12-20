package app.tiviate.ui

import app.tiviate.ui.components.withoutGuideNewMark
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sedate TV (round 6): the guide read "New ACC Huddle New": the app's mark and the guide's own superscript one. */
class GuideNewMarkTest {
    @Test
    fun theGuidesOwnMarkGoesWhenTheAppShowsItsOwn() {
        val sedate = app.tiviate.BuildConfig.SEDATE
        assertEquals(if (sedate) "ACC Huddle" else "ACC Huddle ᴺᵉʷ", withoutGuideNewMark("ACC Huddle ᴺᵉʷ", isNew = true))
        assertEquals(if (sedate) "NFL Football\nRavens at Steelers" else "NFL Football ᴺᵉʷ\nRavens at Steelers", withoutGuideNewMark("NFL Football ᴺᵉʷ\nRavens at Steelers", isNew = true))
        assertEquals("without the app's mark it stays", "ACC Huddle ᴺᵉʷ", withoutGuideNewMark("ACC Huddle ᴺᵉʷ", isNew = false))
        assertEquals("a New in the words stays", "New Girl", withoutGuideNewMark("New Girl", isNew = true))
    }
}
