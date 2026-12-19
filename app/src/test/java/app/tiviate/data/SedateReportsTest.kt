package app.tiviate.data

import app.tiviate.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (gradle -Psedate) sends nothing to Tiviate's developer: no relay, so no report rows and no automatic reports. */
class SedateReportsTest {
    @Test
    fun aSedateBuildHasNoRelay() {
        assertEquals("", Reports.relayFor(sedate = true))
    }

    @Test
    fun withoutTheRelayNothingCanBeSent() {
        val kept = Reports.relay
        try {
            Reports.relay = Reports.relayFor(sedate = true)
            assertFalse("the report rows and the automatic option are hidden", Reports.available)
        } finally {
            Reports.relay = kept
        }
    }

    @Test
    fun tiviateBuildsKeepTheirRelay() {
        assertEquals(Reports.RELAY, Reports.relayFor(sedate = false))
        // Unit tests build without -Psedate: the app under test is Tiviate, unchanged.
        assertFalse(BuildConfig.SEDATE)
        assertTrue(Reports.available)
    }
}
