package app.tiviate.data

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV's sign-in page, where the phone types the account server's address (PhoneLink.Form.SERVER). */
class PhoneLinkServerFormTest {
    private val asked = mutableListOf<Map<String, String>>()
    private val link = PhoneLink(PhoneLink.Form.SERVER, onAsk = { f -> asked.add(f); """{"ok":true,"url":"https://tv.example.com/link?code=ABCD2345"}""" }) {}
    private val http = OkHttpClient()

    @After
    fun tearDown() = link.stop()

    private fun base() = "http://127.0.0.1:${link.port}"

    private fun api(vararg fields: Pair<String, String>): Pair<Int, String> {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return http.newCall(Request.Builder().url(base() + "/api").post(body).build()).execute().use { it.code to it.body.string() }
    }

    @Test
    fun theServerPageHasOneAddressFieldAndTheCode() {
        assertTrue(link.start())
        val page = http.newCall(Request.Builder().url(base() + "/?code=1234").build()).execute().use { it.body.string() }
        assertTrue(page.contains("name=\"address\""))
        assertTrue(page.contains("name=\"code\""))
        assertTrue("shows the sign-in link when the TV answers", page.contains("Continue to sign in"))
        assertFalse("not the playlist page", page.contains("Xtream"))
    }

    @Test
    fun theAddressGoesToTheTvAndTheSignInLinkComesBack() {
        assertTrue(link.start())
        val (status, body) = api("code" to link.code.value, "address" to "tv.example.com")
        assertEquals(200, status)
        assertTrue(body.contains("\"url\":\"https://tv.example.com/link?code=ABCD2345\""))
        assertEquals(mapOf("address" to "tv.example.com"), asked.single())
    }

    @Test
    fun aWrongCodeIsRefusedAndNothingReachesTheTv() {
        assertTrue(link.start())
        val wrong = if (link.code.value == "0000") "1111" else "0000"
        assertEquals(403, api("code" to wrong, "address" to "tv.example.com").first)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun thePlaylistFormsStillHaveTheirOwnPage() {
        val playlist = PhoneLink(PhoneLink.Form.PLAYLIST) {}
        try {
            assertTrue(playlist.start())
            val page = http.newCall(Request.Builder().url("http://127.0.0.1:${playlist.port}/").build()).execute().use { it.body.string() }
            assertTrue(page.contains("Xtream"))
            assertFalse(page.contains("name=\"address\""))
        } finally { playlist.stop() }
    }
}
