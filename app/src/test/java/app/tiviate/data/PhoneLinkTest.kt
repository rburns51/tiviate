package app.tiviate.data

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class PhoneLinkTest {
    private val received = LinkedBlockingQueue<Map<String, String>>()
    private val link = PhoneLink(PhoneLink.Form.PLAYLIST) { received.add(it) }
    private val http = OkHttpClient()

    @After
    fun tearDown() = link.stop()

    private fun base() = "http://127.0.0.1:${link.port}"

    private fun send(vararg fields: Pair<String, String>): Int {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return http.newCall(Request.Builder().url(base() + "/send").post(body).build()).execute().use { it.code }
    }

    @Test
    fun thePhonePageAsksForTheCodeAndThePlaylist() {
        assertTrue(link.start())
        assertTrue(link.port in 8765..8775)
        val page = http.newCall(Request.Builder().url(base() + "/?code=1234").build()).execute().use { it.body!!.string() }
        assertTrue(page.contains("name=\"code\""))
        assertTrue(page.contains("Xtream") && page.contains("M3U"))
    }

    /** Reddit (ImmediateArm7686): a Stalker portal sent from the phone never reached the TV; the page had no place for it. */
    @Test
    fun thePhonePageTakesAStalkerPortal() {
        assertTrue(link.start())
        val page = http.newCall(Request.Builder().url(base() + "/?code=1234").build()).execute().use { it.body!!.string() }
        assertTrue("a Stalker choice", page.contains("value=\"stalker\""))
        assertTrue("its portal and MAC fields", page.contains("name=\"portal\"") && page.contains("name=\"mac\""))
        assertTrue("shown when chosen", page.contains("'stalker'"))
    }

    @Test
    fun onlyTheRightCodeIsAccepted() {
        assertTrue(link.start())
        assertEquals(403, send("code" to ("0000".takeIf { it != link.code.value } ?: "1111"), "type" to "xtream"))
        assertTrue(received.isEmpty())
        assertEquals(200, send("code" to link.code.value, "type" to "xtream", "server" to "http://p.example:8080", "username" to "u", "password" to "p w&x"))
        val fields = received.poll(5, TimeUnit.SECONDS)!!
        assertEquals("xtream", fields["type"])
        assertEquals("p w&x", fields["password"])
        assertTrue("code" !in fields)
    }

    /** Guessing: after 5 wrong codes the TV shows a new one. */
    @Test
    fun wrongCodesChangeTheCode() {
        assertTrue(link.start())
        val first = link.code.value
        repeat(5) { send("code" to (if (first == "9999") "8888" else "9999")) }
        assertNotEquals(first, link.code.value)
    }

    /** A server on any free port with a clock the test moves, so the lock is checked without waiting for it. */
    private val now = AtomicLong(5_000)
    private val guarded = PhoneLink(PhoneLink.Form.PLAYLIST, clock = { now.get() }) { received.add(it) }

    private fun post(vararg fields: Pair<String, String>): Pair<Int, String> {
        val body = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        return http.newCall(Request.Builder().url("http://127.0.0.1:${guarded.port}/send").post(body).build()).execute().use { it.code to it.body.string() }
    }

    private fun wrongCode() = if (guarded.code.value == "0000") "1111" else "0000"

    /** Guessing (4 digits): after 5 wrong codes every code is refused for a while, even the right one. */
    @Test
    fun wrongCodesLockOutEveryCodeForAWhile() {
        assertTrue(guarded.start(0..0))
        try {
            repeat(5) { assertEquals(403, post("code" to wrongCode()).first) }
            val (status, body) = post("code" to guarded.code.value, "type" to "xtream")
            assertEquals("the right code is refused while locked", 429, status)
            assertTrue("the page is told how long to wait", "\"wait\":30" in body)
            now.addAndGet(29_000)
            assertEquals(429, post("code" to guarded.code.value).first)
            assertTrue("nothing reached the TV", received.isEmpty())
            now.addAndGet(1_000)
            assertEquals("the right code works once the wait is over", 200, post("code" to guarded.code.value, "type" to "xtream").first)
            assertEquals("xtream", received.poll(5, TimeUnit.SECONDS)!!["type"])
        } finally {
            guarded.stop()
        }
    }

    /** Each lock is twice as long as the last, up to an hour: about 35 guesses in the first hour, then 5 an hour. */
    @Test
    fun guessesPerHourStayFew() {
        assertTrue(guarded.start(0..0))
        try {
            val end = now.get() + 3_600_000
            var guesses = 0
            for (i in 0 until 200) {
                if (now.get() >= end) break
                val (status, body) = post("code" to wrongCode())
                if (status == 429) now.addAndGet(Regex("\"wait\":(\\d+)").find(body)!!.groupValues[1].toLong() * 1_000) else guesses++
            }
            assertEquals(35, guesses)
        } finally {
            guarded.stop()
        }
    }

    /** Guesses sent at the same moment still get only 5 tries at a code. */
    @Test
    fun guessesAtOnceStillGetFiveTries() {
        assertTrue(guarded.start(0..0))
        val pool = Executors.newFixedThreadPool(20)
        try {
            val wrong = wrongCode()
            val answers = (1..20).map { pool.submit<Int> { post("code" to wrong).first } }.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(5, answers.count { it == 403 })
            assertEquals(15, answers.count { it == 429 })
        } finally {
            pool.shutdownNow()
            guarded.stop()
        }
    }

    /** While locked every code is refused, so the TV answers at once instead of first reading (up to 40 MB of) a body. */
    @Test
    fun aLockedTvAnswersBeforeReadingTheBody() {
        assertTrue(guarded.start(0..0))
        try {
            repeat(5) { assertEquals(403, post("code" to wrongCode()).first) }
            java.net.Socket("127.0.0.1", guarded.port).use { s ->
                s.soTimeout = 5_000
                val started = System.nanoTime()
                s.getOutputStream().apply { write("POST /send HTTP/1.1\r\nHost: tv\r\nContent-Length: 40000000\r\n\r\n".toByteArray()); flush() }
                val status = s.getInputStream().bufferedReader().readLine()
                assertEquals("HTTP/1.1 429 Too Many Requests", status)
                assertTrue("answered promptly", System.nanoTime() - started < 3_000_000_000L)
            }
            now.addAndGet(30_000)
            assertEquals("the count of wrong codes is unchanged", 403, post("code" to wrongCode()).first)
        } finally {
            guarded.stop()
        }
    }

    /** The real user: a typo, then the right code, goes straight through and keeps the code on the TV. */
    @Test
    fun aTypoThenTheRightCodeGoesThrough() {
        assertTrue(guarded.start(0..0))
        try {
            val code = guarded.code.value
            assertEquals(403, post("code" to wrongCode()).first)
            assertEquals(200, post("code" to code, "type" to "m3u").first)
            assertEquals(code, guarded.code.value)
            assertFalse(received.poll(5, TimeUnit.SECONDS).isNullOrEmpty())
        } finally {
            guarded.stop()
        }
    }

    @Test
    fun formsAreDecoded() {
        assertEquals(mapOf("a" to "x y", "b" to "é&=", "c" to ""), PhoneLink.parseForm("a=x+y&b=%C3%A9%26%3D&c="))
    }

    /** Organise from your phone (0.7.4): the page's questions go to the TV only with the right code. */
    @Test
    fun theOrganiserAnswersOnlyWithTheRightCode() {
        val asked = LinkedBlockingQueue<Map<String, String>>()
        val organiser = PhoneLink(PhoneLink.Form.ORGANISE, onAsk = { f -> asked.add(f); """{"groups":[]}""" }) {}
        assertTrue(organiser.start())
        try {
            fun ask(code: String) = http.newCall(
                Request.Builder().url("http://127.0.0.1:${organiser.port}/api").post(FormBody.Builder().add("code", code).add("action", "groups").build()).build(),
            ).execute().use { it.code to it.body.string() }
            val wrong = if (organiser.code.value == "0000") "1111" else "0000"
            assertEquals(403, ask(wrong).first)
            assertTrue("nothing asked of the TV", asked.isEmpty())
            assertEquals(200 to """{"groups":[]}""", ask(organiser.code.value))
            assertEquals(mapOf("action" to "groups"), asked.poll(2, TimeUnit.SECONDS))
            val page = http.newCall(Request.Builder().url("http://127.0.0.1:${organiser.port}/").build()).execute().use { it.body.string() }
            assertTrue("its own page", "/api" in page && "Download backup" in page)
        } finally {
            organiser.stop()
        }
    }
}
