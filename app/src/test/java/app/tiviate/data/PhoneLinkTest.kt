package app.tiviate.data

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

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

    private fun get(port: Int, path: String = "/") = http.newCall(Request.Builder().url("http://127.0.0.1:$port$path").build()).execute().use { it.code to it.body.string() }

    /** A port nobody listens on, taken and given back (so a test can ask for exactly that one). */
    private fun freePort() = java.net.ServerSocket(0).use { it.localPort }

    /**
     * Reddit (18 Dec 2026): "adding a playlist by phone/qr code isnt working. Url just doesn't open". On some systems
     * (macOS: these tests failed whenever another program held 127.0.0.1:8765) a port another program listens on for
     * one address still opens for this page: the page then "started", and the address led to the other program.
     * Android refuses such a port by itself; there the any-free-port fallback is what this test exercises.
     */
    @Test
    fun aPortAnotherProgramAnswersOnIsSkipped() {
        val other = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        val taken = other.localPort
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) {
                val s = runCatching { other.accept() }.getOrNull() ?: break
                runCatching { s.use { it.getOutputStream().write("HTTP/1.0 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nother".toByteArray()) } }
            }
        }
        try {
            assertTrue(link.start(taken..taken))
            val (status, page) = get(link.port)
            assertEquals(200, status)
            assertTrue("this page, not the other program's", page.contains("name=\"code\""))
        } finally {
            other.close()
        }
    }

    /** Every port of the range taken: the panel said "connect this TV to your Wi-Fi". Any free port is used then. */
    @Test
    fun whenThePortsAreAllTakenAnyFreePortIsUsed() {
        java.net.ServerSocket(0).use { taken ->
            assertTrue(link.start(taken.localPort..taken.localPort))
            assertNotEquals(taken.localPort, link.port)
            assertTrue(get(link.port).second.contains("name=\"code\""))
        }
    }

    /** One failed accept ended the page for good while the TV still showed its address. */
    @Test
    fun aFailedAcceptDoesNotEndThePage() {
        val failed = java.util.concurrent.atomic.AtomicBoolean()
        link.open = { port ->
            object : java.net.ServerSocket(port) {
                override fun accept(): java.net.Socket {
                    if (failed.compareAndSet(false, true)) throw java.io.IOException("connection reset before it was accepted")
                    return super.accept()
                }
            }
        }
        val port = freePort()
        assertTrue(link.start(port..port))
        assertTrue(failed.get())
        assertTrue(get(link.port).second.contains("name=\"code\""))
        assertTrue(link.answers())
    }

    /** Accept failing every time: the page closes itself, says so, and the next start opens it again. */
    @Test
    fun aPageThatDiedIsStartedAgain() {
        var broken = true
        link.open = { port ->
            object : java.net.ServerSocket(port) {
                override fun accept(): java.net.Socket = if (broken) throw java.io.IOException("no file handles") else super.accept()
            }
        }
        val port = freePort()
        link.start(port..port)
        val until = System.currentTimeMillis() + 10_000
        while (link.running() && System.currentTimeMillis() < until) Thread.sleep(50)
        assertTrue("closed after failing again and again", !link.running())
        assertTrue(!link.answers())
        broken = false
        assertTrue(link.start(port..port))
        assertTrue(link.answers())
        assertTrue(get(link.port).second.contains("name=\"code\""))
    }

    @Test
    fun stoppedMeansNotRunningAndStartingTwiceKeepsThePort() {
        assertTrue(!link.running() && !link.answers())
        assertTrue(link.start())
        val port = link.port
        assertTrue(link.start())
        assertEquals(port, link.port)
        link.stop()
        assertTrue(!link.running() && !link.answers())
        assertTrue("and it can be shown again", link.start() && link.answers())
    }

    /**
     * A browser set to try https first sends a TLS hello to this plain-http page. Left unanswered for the 20-second
     * read timeout, the phone looked as if the address didn't open. The page hangs up at once, so the browser falls
     * back to http straight away.
     */
    @Test
    fun anHttpsAttemptIsRefusedAtOnce() {
        assertTrue(link.start())
        java.net.Socket("127.0.0.1", link.port).use { s ->
            s.soTimeout = 3_000
            // The start of a TLS 1.x ClientHello record, with no line break in it.
            s.getOutputStream().apply { write(byteArrayOf(22, 3, 1, 0, 100, 1, 0, 0, 96, 3, 3) + ByteArray(96) { 0x41 }); flush() }
            val end = runCatching { s.getInputStream().read() }
            assertTrue("hung up, not left waiting: $end", end.getOrNull() == -1 || end.exceptionOrNull() is java.net.SocketException && end.exceptionOrNull() !is java.net.SocketTimeoutException)
        }
        assertTrue("and plain http still works", get(link.port).second.contains("name=\"code\""))
    }

    /** The name the page gives itself is not the code and is not a way in. */
    @Test
    fun theSelfCheckGivesNothingAway() {
        assertTrue(link.start())
        val (status, body) = get(link.port, "/alive")
        assertEquals(200, status)
        assertTrue(body != link.code.value && body.matches(Regex("tiviate-[0-9a-f]+")))
        assertEquals(403, send("code" to body))
    }
}
