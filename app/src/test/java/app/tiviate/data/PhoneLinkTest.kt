package app.tiviate.data

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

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
            // With at most 8 requests served at once (fix/phone-link-large-request-memory), a few of the 20 may get
            // "busy" (503) without their code being read: what matters is that only 5 codes were compared.
            assertEquals(15, answers.count { it == 429 || it == 503 })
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

    /** A server on any free port, so another app on 8765 can't answer in its place. */
    private val local = PhoneLink(PhoneLink.Form.PLAYLIST) { received.add(it) }

    private fun localUrl(path: String) = "http://127.0.0.1:${local.port}$path"

    /** A request that claims a body of [length] bytes and sends only its first few. */
    private fun claim(length: Int) = Socket("127.0.0.1", local.port).apply {
        soTimeout = 3_000
        getOutputStream().apply {
            write("POST /send HTTP/1.1\r\nHost: tv\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: $length\r\n\r\ncode=".toByteArray())
            flush()
        }
    }

    /** Request threads of this test's server: ones left over from other tests (still waiting out a socket) don't count. */
    private val earlierThreads = Thread.getAllStackTraces().keys.filter { it.name == PhoneLink.CLIENT_THREAD }.map { it.id }.toSet()
    private fun clientThreads() = Thread.getAllStackTraces().keys.filter { it.name == PhoneLink.CLIENT_THREAD && it.id !in earlierThreads }

    /** The first line of the TV's answer, or null when it closed or reset without one. */
    private fun statusLine(s: Socket): String? = runCatching { s.getInputStream().bufferedReader().readLine() }.getOrNull()

    // The JVM counts what each thread allocates; reached by reflection, as java.lang.management isn't in android.jar.
    private val threadMx = runCatching { Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null) }.getOrNull()
    private val allocatedBy = runCatching {
        Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
    }.getOrNull()

    /** Memory set aside so far by the threads still serving requests. */
    private fun clientAllocatedBytes(): Long = clientThreads().sumOf { (allocatedBy!!.invoke(threadMx, it.id) as Long).coerceAtLeast(0) }

    /**
     * Requests that claim a 40 MB body and send nothing cost only what they send, and the TV still answers. Only one
     * large body is read at a time, so of three such requests one waits for its body and two are refused.
     */
    @Test
    fun aClaimedHugeBodyIsNotSetAsideBeforeItArrives() {
        assumeTrue("the JVM counts allocations per thread", threadMx != null && allocatedBy != null && clientAllocatedBytes() >= 0)
        assertTrue(local.start(0..0))
        val sockets = List(3) { claim(40 * 1024 * 1024) }
        try {
            val started = System.nanoTime()
            assertEquals(200, http.newCall(Request.Builder().url(localUrl("/")).build()).execute().use { it.code })
            assertTrue("a normal request is answered at once", System.nanoTime() - started < 2_000_000_000)
            val until = System.nanoTime() + 1_500_000_000
            while (System.nanoTime() < until) {
                assertTrue("nothing near the claimed 40 MB per request is set aside", clientAllocatedBytes() < 8 * 1024 * 1024)
                Thread.sleep(50)
            }
            assertTrue("one request is still waiting for its body", clientThreads().isNotEmpty())
        } finally {
            sockets.forEach { it.close() }
            local.stop()
        }
    }

    /** Connections past the limit are closed at once instead of each holding a thread for 20 s. */
    @Test
    fun extraConnectionsAreClosedAtOnce() {
        assertTrue(local.start(0..0))
        // Small claimed bodies, so they all wait for their body instead of one being refused as a second large one.
        val held = List(PhoneLink.MAX_CLIENTS) { claim(1_000) }
        try {
            Socket("127.0.0.1", local.port).use { extra ->
                extra.soTimeout = 3_000
                val answer = extra.getInputStream().bufferedReader()
                assertEquals("told the TV is busy, not just cut off", "HTTP/1.1 503 Service Unavailable", answer.readLine())
                val headers = generateSequence { answer.readLine()?.takeIf { it.isNotEmpty() } }.toList()
                assertTrue("try again in a second", "Retry-After: 1" in headers)
                assertEquals("""{"ok":false}""", answer.readLine())
                assertEquals("then closed", null, answer.readLine())
            }
        } finally {
            held.forEach { it.close() }
        }
        try {
            // Once those go, their places are free again.
            var code = 0
            val until = System.nanoTime() + 3_000_000_000
            while (code != 200 && System.nanoTime() < until) {
                code = runCatching { http.newCall(Request.Builder().url(localUrl("/")).build()).execute().use { it.code } }.getOrDefault(0)
                if (code != 200) Thread.sleep(50)
            }
            assertEquals(200, code)
        } finally {
            local.stop()
        }
    }

    /**
     * A connection that sends one header line every so often can't keep its place forever (the 20 s wait for each
     * byte never runs out): the request line and headers must all arrive within a time limit, so 8 of them can't
     * shut out the real phone.
     */
    @Test
    fun slowHeadersCantHoldEveryPlace() {
        local.headerTimeoutMs = 600
        assertTrue(local.start(0..0))
        val drippers = List(PhoneLink.MAX_CLIENTS) {
            Socket("127.0.0.1", local.port).apply {
                soTimeout = 4_000
                getOutputStream().apply { write("GET / HTTP/1.1\r\n".toByteArray()); flush() }
            }
        }
        val drip = thread(isDaemon = true) {
            repeat(40) {
                drippers.forEach { s -> runCatching { s.getOutputStream().apply { write("X-Wait: 1\r\n".toByteArray()); flush() } } }
                Thread.sleep(100)
            }
        }
        try {
            drippers.forEach { s ->
                val r = runCatching { s.getInputStream().read() }
                assertTrue("the TV gave up on the slow request", r.exceptionOrNull() !is java.net.SocketTimeoutException && (r.isFailure || r.getOrNull() == -1))
            }
            var code = 0
            val until = System.nanoTime() + 2_000_000_000
            while (code != 200 && System.nanoTime() < until) {
                code = runCatching { http.newCall(Request.Builder().url(localUrl("/")).build()).execute().use { it.code } }.getOrDefault(0)
                if (code != 200) Thread.sleep(50)
            }
            assertEquals("the real phone gets in while the slow ones still drip", 200, code)
            assertTrue(drip.isAlive)
        } finally {
            drippers.forEach { it.close() }
            local.stop()
        }
    }

    /**
     * The same for the body: a connection that sends one byte of it every so often can't keep its place forever,
     * as the whole body must arrive within a time limit, so 8 of them can't shut out the real phone.
     */
    @Test
    fun slowBodiesCantHoldEveryPlace() {
        local.minBodyTimeoutMs = 600
        assertTrue(local.start(0..0))
        val code = local.code.value
        val drippers = List(PhoneLink.MAX_CLIENTS) { claim(1_000).apply { soTimeout = 4_000 } }
        val drip = thread(isDaemon = true) {
            repeat(40) {
                drippers.forEach { s -> runCatching { s.getOutputStream().apply { write("x".toByteArray()); flush() } } }
                Thread.sleep(100)
            }
        }
        try {
            drippers.forEach { s ->
                val r = runCatching { s.getInputStream().read() }
                assertTrue("the TV gave up on the slow body", r.exceptionOrNull() !is java.net.SocketTimeoutException && (r.isFailure || r.getOrNull() == -1))
            }
            var status = 0
            val until = System.nanoTime() + 2_000_000_000
            while (status != 200 && System.nanoTime() < until) {
                status = runCatching { http.newCall(Request.Builder().url(localUrl("/")).build()).execute().use { it.code } }.getOrDefault(0)
                if (status != 200) Thread.sleep(50)
            }
            assertEquals("the real phone gets in while the slow ones still drip", 200, status)
            assertTrue(drip.isAlive)
            assertEquals("slow bodies are not counted as wrong codes", code, local.code.value)
        } finally {
            drippers.forEach { it.close() }
            local.stop()
        }
    }

    /** Endless header lines sent quickly are cut off after a fixed number, not read until the time limit. */
    @Test
    fun endlessHeaderLinesAreCutOff() {
        assertTrue(local.start(0..0))
        try {
            Socket("127.0.0.1", local.port).use { s ->
                s.soTimeout = 3_000
                s.getOutputStream().apply { write(("GET / HTTP/1.1\r\n" + "X-More: 1\r\n".repeat(200)).toByteArray()); flush() }
                val r = runCatching { s.getInputStream().read() }
                assertTrue("closed without waiting", r.exceptionOrNull() !is java.net.SocketTimeoutException && (r.isFailure || r.getOrNull() == -1))
            }
        } finally {
            local.stop()
        }
    }

    /** Only one body over 1 MB is read at a time: a second one is refused at once (each costs several times its size). */
    @Test
    fun onlyOneLargeBodyAtATime() {
        assertTrue(local.start(0..0))
        val both = List(2) { claim(2 * 1024 * 1024).apply { soTimeout = 2_000 } }
        try {
            val answers = both.map { statusLine(it) }
            assertEquals("one is refused", listOf("HTTP/1.1 503 Service Unavailable"), answers.filterNotNull())
            assertEquals("the other is still being read", 1, answers.count { it == null })
        } finally {
            both.forEach { it.close() }
            local.stop()
        }
    }

    /** A real M3U file of some MB still arrives whole. */
    @Test
    fun aLargePlaylistFileStillArrives() {
        assertTrue(local.start(0..0))
        try {
            val m3u = "#EXTM3U\n" + (1..60_000).joinToString("\n") { "#EXTINF:-1,Channel $it\nhttp://tv.example/live/$it.ts" }
            assertTrue(m3u.length > 3_000_000)
            val body = FormBody.Builder().add("code", local.code.value).add("type", "file").add("m3u", m3u).build()
            assertEquals(200, http.newCall(Request.Builder().url(localUrl("/send")).post(body).build()).execute().use { it.code })
            assertEquals(m3u, received.poll(5, TimeUnit.SECONDS)!!["m3u"])
        } finally {
            local.stop()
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

    /** Sedate: the phone's page opens on the kind of playlist the TV shows, and has a place for the guide address. */
    @Test
    fun thePhonePageOpensOnTheTvsKindAndTakesAGuideAddress() {
        link.startType = "m3u"
        assertTrue(link.start())
        val page = http.newCall(Request.Builder().url(base() + "/?code=1234").build()).execute().use { it.body!!.string() }
        assertTrue("M3U link is the one picked", page.contains("value=\"m3u\" checked") && !page.contains("value=\"xtream\" checked"))
        assertTrue("its fields show, the others don't", page.contains("<div id=\"m3u\">") && page.contains("<div id=\"xtream\" class=\"hide\">"))
        assertTrue("a guide address for a link and for a file", page.contains("name=\"epg\"") && page.contains("name=\"epg_file\""))
    }

    /** Sedate: picking another kind on the phone tells the TV, with the right code only, and nothing but a known kind. */
    @Test
    fun theKindPickedOnThePhoneReachesTheTv() {
        val kinds = LinkedBlockingQueue<String>()
        val following = PhoneLink(PhoneLink.Form.PLAYLIST, onType = { kinds.add(it) }) { received.add(it) }
        try {
            assertTrue(following.start())
            fun pick(code: String, type: String): Int {
                val body = FormBody.Builder().add("code", code).add("type", type).build()
                return http.newCall(Request.Builder().url("http://127.0.0.1:${following.port}/type").post(body).build()).execute().use { it.code }
            }
            val right = following.code.value
            assertEquals(403, pick(if (right == "0000") "1111" else "0000", "m3u"))
            assertTrue("a wrong code changes nothing", kinds.isEmpty())
            assertEquals(200, pick(right, "m3u"))
            assertEquals("m3u", kinds.poll(5, TimeUnit.SECONDS))
            assertEquals(200, pick(right, "<script>"))
            assertTrue("an unknown kind is dropped", kinds.poll(300, TimeUnit.MILLISECONDS) == null)
            assertTrue("and nothing was added as a playlist", received.isEmpty())
        } finally { following.stop() }
    }

    /** A page nobody follows (API keys, or a caller that doesn't ask) has no /type at all. */
    @Test
    fun withoutAFollowerThereIsNoKindRequest() {
        assertTrue(link.start())
        val body = FormBody.Builder().add("code", link.code.value).add("type", "m3u").build()
        assertEquals(404, http.newCall(Request.Builder().url(base() + "/type").post(body).build()).execute().use { it.code })
    }
}
