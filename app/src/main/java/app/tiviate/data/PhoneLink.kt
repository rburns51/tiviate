package app.tiviate.data

import app.tiviate.ui.I18n
import app.tiviate.ui.t
import app.tiviate.ui.ts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread

/**
 * "Easier with your phone": while a screen shows it, the TV serves a small page on the home network. The phone
 * opens it (QR code or address), and with the 4-digit code shown on the TV sends a playlist (login, link or M3U
 * file) or API keys, or (ORGANISE) organises the channels through [onAsk], whose answer goes back as JSON.
 * Only the right code is accepted; after each [MAX_WRONG] wrong ones the TV shows a new code and refuses every code
 * for a while, twice as long each time (see [checkCode]), so the 10,000 codes can't simply all be tried.
 */
class PhoneLink(
    private val form: Form,
    private val onAsk: ((Map<String, String>) -> String)? = null,
    /** PLAYLIST: the kind of playlist picked on the phone's page ([TYPES]), so the TV's form can follow it. */
    private val onType: ((String) -> Unit)? = null,
    /** Milliseconds from a clock that never jumps (not the wall clock); tests pass their own. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onReceive: (Map<String, String>) -> Unit,
) {
    /**
     * SYNC: another device on the Wi-Fi syncs with this one (Settings → Sync); it has no page of its own.
     * SERVER: Sedate TV's sign-in, before a server is known: the phone types the account server's address on its own
     * page and goes through [onAsk] (the TV checks the server and answers with the phone's sign-in link).
     */
    enum class Form { PLAYLIST, KEYS, ORGANISE, SYNC, SERVER }

    private val random = SecureRandom()
    private val _code = MutableStateFlow(newCode())
    val code: StateFlow<String> = _code
    /** PLAYLIST: the kind of playlist the TV's form shows ([TYPES]); the phone's page opens on the same one. */
    @Volatile var startType = "xtream"
    @Volatile var port = 0
        private set
    @Volatile private var server: ServerSocket? = null
    // Guessing: wrong codes since the last lock, locks so far, and when the current lock ends (by [clock]).
    private val guard = Any()
    private var wrong = 0
    private var locks = 0
    private var lockedUntil: Long? = null
    private val clients = Semaphore(MAX_CLIENTS)
    /** Bodies over [LARGE_BODY] being read: one at a time, as each costs several times its size until it's checked. */
    private val largeBodies = Semaphore(1)
    /** How long the request line and headers may take to arrive in all; tests shorten it. */
    internal var headerTimeoutMs = HEADER_TIMEOUT_MS
    /** The least time a body may take to arrive in all (more for a large one, see [readBody]); tests shorten it. */
    internal var minBodyTimeoutMs = MIN_BODY_TIMEOUT_MS
    /** Says "this is me" on /alive: not a secret, it only tells this page from another program on the same port. */
    private val name = "tiviate-" + java.lang.Long.toHexString(random.nextLong())
    /** Opens the listening socket; tests pass one that fails. */
    internal var open: (Int) -> ServerSocket = { ServerSocket(it) }

    /**
     * Starts listening on the first port of 8765–8775 that this page really answers on, or on any free port when
     * all eleven are taken; false only when nothing can be opened. Safe to call again: a page that died is restarted.
     */
    fun start(): Boolean = start(8765..8775)

    @Synchronized
    internal fun start(ports: IntRange): Boolean {
        if (running()) return true
        stop()
        // On some systems a port opens although another program already listens on it for one address of the device
        // (macOS, where the tests run; Android refuses such a port by itself). So a port where something else answers
        // is passed over. When the check gets no answer, or has taken too long, the port that opened is kept, as
        // before the check existed.
        var spare: ServerSocket? = null
        val giveUpAt = System.nanoTime() + START_BUDGET_MS * 1_000_000L
        for (p in ports.toList() + 0) {
            val ss = runCatching { open(p) }.getOrNull() ?: continue
            listen(ss)
            val who = if (System.nanoTime() < giveUpAt) whoAnswers(ss.localPort) else null
            if (who != false) { runCatching { spare?.close() }; return use(ss) }
            if (spare == null) spare = ss else runCatching { ss.close() }
        }
        return spare?.let { use(it) } ?: false
    }

    private fun use(ss: ServerSocket): Boolean {
        server = ss
        port = ss.localPort
        return true
    }

    private fun listen(ss: ServerSocket) {
        thread(name = "phone-link", isDaemon = true) {
            var failures = 0
            while (!ss.isClosed) {
                // One failed accept (a connection reset before it was taken, no free file handle for a moment) must
                // not end the page while the TV still shows its address. Many in a row: closed, so [start] reopens it.
                val socket = try { ss.accept() } catch (e: Exception) {
                    if (ss.isClosed) break
                    if (++failures >= MAX_ACCEPT_FAILURES) { runCatching { ss.close() }; break }
                    runCatching { Thread.sleep(100) }
                    continue
                }
                failures = 0
                serve(socket)
            }
        }
    }

    /**
     * Each request on its own thread, at most [MAX_CLIENTS] at once; more get a short "busy, try again in a second"
     * and are closed straight away, so idle connections can't pile up threads (each may wait 20 s for its next byte).
     * The answer is a few bytes into an empty send buffer, so it doesn't hold up this accept thread.
     */
    private fun serve(socket: Socket) {
        if (!clients.tryAcquire()) {
            runCatching { socket.getOutputStream().write(BUSY); socket.shutdownOutput() }
            runCatching { socket.close() }
            return
        }
        runCatching {
            thread(name = CLIENT_THREAD, isDaemon = true) {
                try { runCatching { socket.use { handle(it) } } } finally { clients.release() }
            }
        }.onFailure { clients.release(); runCatching { socket.close() } }
    }

    /** True while the page is being served. */
    fun running(): Boolean = server?.isClosed == false

    /**
     * Asks this device's own page for its name, as a phone's browser would ask for the page: true when this page
     * answered, false when something else did, null when nothing did in time. Off the calling thread (Android
     * refuses network calls on the main one) and never longer than [CHECK_MS].
     */
    private fun whoAnswers(port: Int): Boolean? {
        var mine: Boolean? = null
        val asking = thread(isDaemon = true) {
            mine = runCatching {
                Socket().use { s ->
                    s.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), port), CHECK_MS)
                    s.soTimeout = CHECK_MS
                    // Connected: from here a wrong answer or a dropped connection is another program's doing; only
                    // silence until the timeout stays "don't know".
                    try {
                        s.getOutputStream().apply { write("GET /alive HTTP/1.0\r\n\r\n".toByteArray()); flush() }
                        String(s.getInputStream().readBytes(), Charsets.UTF_8).endsWith("\r\n\r\n$name")
                    } catch (e: java.net.SocketTimeoutException) {
                        null
                    } catch (e: java.io.IOException) {
                        false
                    }
                }
            }.getOrNull()
        }
        runCatching { asking.join(CHECK_MS.toLong()) }
        return mine
    }

    /** Whether the page answers right now (false also when it was never started). It waits: not for the main thread. */
    fun answers(): Boolean = running() && whoAnswers(port) == true

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    /** "http://192.168.1.9:8765", or null when the TV isn't on a network. */
    fun address(): String? = localAddress()?.let { "http://$it:$port" }

    /** The address with the code, for the QR code (scanning fills the code in). */
    fun link(): String? = address()?.let { "$it/?code=${code.value}" }

    private fun newCode() = "%04d".format(random.nextInt(10_000))

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        // The request line and headers must all arrive within [headerTimeoutMs], and at most [MAX_HEADER_LINES] of
        // them: one header line every few seconds would otherwise keep a place forever (each wait is 20 s).
        val deadline = System.nanoTime() + headerTimeoutMs * 1_000_000
        // A browser that tries https first sends a TLS hello (first byte 22) and waits. This page is plain http:
        // hang up at once so it falls back to http now, not after the 20 seconds a silent server would cost it.
        socket.soTimeout = headerTimeoutMs.coerceIn(1, 20_000).toInt()
        input.mark(1)
        if (input.read() == TLS_HANDSHAKE) return
        input.reset()
        val request = readLine(input, socket, deadline)?.split(' ') ?: return
        val method = request.getOrNull(0).orEmpty()
        val path = request.getOrNull(1).orEmpty().substringBefore('?')
        var length = 0
        var lines = 0
        while (true) {
            if (++lines > MAX_HEADER_LINES) return
            val line = readLine(input, socket, deadline) ?: return
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("Content-Length", ignoreCase = true)) length = line.substring(colon + 1).trim().toIntOrNull() ?: 0
        }
        when {
            method == "GET" && path == "/alive" -> respond(out, 200, "text/plain; charset=utf-8", name)
            method == "GET" && path == "/" -> respond(out, 200, "text/html; charset=utf-8", when (form) { Form.ORGANISE -> organiserPage(); Form.SERVER -> serverPage(); else -> page() })
            method == "POST" && (path == "/send" || (path == "/api" && onAsk != null) || (path == "/type" && onType != null)) -> {
                // Locked: every code is refused anyway, so answer before reading (up to 40 MB of) a body to compare one.
                lockLeft().takeIf { it > 0 }?.let { return tooMany(socket, input, out, it, length) }
                if (length !in 0..MAX_BODY) return respond(out, 413, JSON, """{"ok":false}""")
                if (length <= LARGE_BODY) return receive(out, path, parseForm(readBody(input, socket, length)))
                if (!largeBodies.tryAcquire()) return busy(socket, input, out, length)
                try { receive(out, path, parseForm(readBody(input, socket, length))) } finally { largeBodies.release() }
            }
            else -> respond(out, 404, "text/plain; charset=utf-8", "Not found")
        }
    }

    /** Checks the code (see [checkCode]), then hands the fields to the TV. */
    private fun receive(out: OutputStream, path: String, fields: Map<String, String>) {
        val waitMs = checkCode(fields["code"].orEmpty().trim())
        if (waitMs > 0) return respond(out, 429, JSON, waitBody(waitMs))
        if (waitMs < 0) return respond(out, 403, JSON, """{"ok":false}""")
        if (path == "/api") {
            val answer = runCatching { onAsk!!.invoke(fields - "code") }.getOrElse { """{"error":"failed"}""" }
            return respond(out, 200, JSON, answer)
        }
        if (path == "/type") {
            // Only the kind of playlist, and only one this page offers: nothing else is taken from this request.
            fields["type"]?.takeIf { it in TYPES }?.let { onType!!.invoke(it) }
            return respond(out, 200, JSON, """{"ok":true}""")
        }
        onReceive(fields - "code")
        respond(out, 200, JSON, """{"ok":true}""")
    }

    /**
     * 0 for the right code, -1 for a wrong one, or the milliseconds left while every code is refused. Each
     * [MAX_WRONG] wrong codes start a lock of [FIRST_LOCK_MS], doubling up to [MAX_LOCK_MS]: about 35 guesses in the
     * first hour, then 5 an hour, against 10,000 codes. A right code doesn't reset the count, or a guesser could
     * slip 4 tries between each of the real phone's requests forever. Checked under a lock, so guesses sent at the
     * same moment can't all be compared before the first lock starts; nothing sleeps, so no thread is held.
     */
    private fun checkCode(given: String): Long = synchronized(guard) {
        val now = clock()
        lockedUntil?.let { if (now < it) return it - now }
        if (MessageDigest.isEqual(given.toByteArray(), code.value.toByteArray())) return 0
        if (++wrong >= MAX_WRONG) {
            wrong = 0
            _code.value = newCode()
            lockedUntil = now + (FIRST_LOCK_MS shl locks.coerceAtMost(20)).coerceAtMost(MAX_LOCK_MS)
            locks++
        }
        -1
    }

    /** The milliseconds left of the current lock, or 0 when codes are being checked. Changes no count. */
    private fun lockLeft(): Long = synchronized(guard) { lockedUntil?.let { (it - clock()).coerceAtLeast(0) } ?: 0 }

    private fun waitBody(waitMs: Long) = """{"ok":false,"wait":${(waitMs + 999) / 1000}}"""

    /**
     * 429 without reading the body. Then up to 64 KB of what the client already sent is read and dropped (1 s at
     * most), because closing with unread data resets the connection and a phone could lose the answer to that.
     */
    private fun tooMany(socket: Socket, input: InputStream, out: OutputStream, waitMs: Long, length: Int) {
        respond(out, 429, JSON, waitBody(waitMs))
        runCatching {
            socket.shutdownOutput()
            socket.soTimeout = 1_000
            val buf = ByteArray(8_192)
            var left = length.coerceIn(0, 65_536)
            while (left > 0) { val n = input.read(buf, 0, minOf(buf.size, left)); if (n < 0) break; left -= n }
        }
    }

    /**
     * Another large body is being read: [BUSY] at once, without reading this one. Then up to 64 KB of what the client
     * already sent is read and dropped (1 s at most), because closing with unread data resets the connection and the
     * client could lose the answer to that.
     */
    private fun busy(socket: Socket, input: InputStream, out: OutputStream, length: Int) {
        out.write(BUSY)
        out.flush()
        runCatching {
            socket.shutdownOutput()
            socket.soTimeout = 1_000
            val buf = ByteArray(8_192)
            var left = length.coerceIn(0, 65_536)
            while (left > 0) { val n = input.read(buf, 0, minOf(buf.size, left)); if (n < 0) break; left -= n }
        }
    }

    /**
     * The body as text. The buffer grows only as bytes arrive (doubling, up to [length]), so a request that
     * claims 40 MB and sends nothing costs nothing, while a real upload ends in one array of its own size.
     * The whole body must arrive in time (at least [MIN_BODY_RATE] bytes a second, and never less than
     * [minBodyTimeoutMs]): a byte every few seconds would otherwise keep a place forever, as with slow headers.
     */
    private fun readBody(input: InputStream, socket: Socket, length: Int): String {
        val deadline = System.nanoTime() + maxOf(minBodyTimeoutMs, length * 1_000L / MIN_BODY_RATE) * 1_000_000
        var body = ByteArray(minOf(length, FIRST_BUFFER))
        var read = 0
        while (read < length) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) throw java.io.IOException("The body didn't arrive in time")
            socket.soTimeout = left.coerceIn(1, 20_000).toInt()
            if (read == body.size) body = body.copyOf(minOf(length, body.size * 2))
            val n = input.read(body, read, body.size - read)
            if (n < 0) break
            read += n
        }
        return String(body, 0, read, Charsets.UTF_8)
    }

    /** One line of the request, or null when it is too long or doesn't arrive by [deadline] (System.nanoTime). */
    private fun readLine(input: InputStream, socket: Socket, deadline: Long): String? {
        val sb = StringBuilder()
        while (sb.length < 8_192) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            socket.soTimeout = left.coerceIn(1, 20_000).toInt()
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun respond(out: OutputStream, status: Int, type: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) { 200 -> "OK"; 403 -> "Forbidden"; 404 -> "Not Found"; 429 -> "Too Many Requests"; else -> "Error" }
        out.write("HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    /** The phone's page, in the app's language: the code, then the playlist (or keys) fields, then Send. */
    private fun page(): String {
        fun h(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("<", "\\u003c").replace(">", "\\u003e") + "\""
        fun field(label: String, name: String, type: String = "text", hint: String = "") =
            """<label for="$name">${h(label)}</label><input id="$name" name="$name" type="$type" placeholder="${h(hint)}" autocomplete="off" autocapitalize="off" spellcheck="false">"""
        // The page opens on the kind of playlist the TV shows.
        val start = startType.takeIf { it in TYPES } ?: "xtream"
        fun on(type: String) = if (type == start) " checked" else ""
        fun hide(type: String) = if (type == start) "" else """ class="hide""""
        val fields = when (form) {
            Form.PLAYLIST -> """
                <div class="tabs" role="radiogroup">
                  <label><input type="radio" name="type" value="xtream"${on("xtream")}><span>${h(t("Xtream Codes"))}</span></label>
                  <label><input type="radio" name="type" value="m3u"${on("m3u")}><span>${h(t("M3U link"))}</span></label>
                  <label><input type="radio" name="type" value="file"${on("file")}><span>${h(t("M3U file"))}</span></label>
                  <label><input type="radio" name="type" value="stalker"${on("stalker")}><span>${h(t("Stalker portal"))}</span></label>
                </div>
                <div id="xtream"${hide("xtream")}>${field(t("Server"), "server", "url", "http://provider.example:8080")}${field(t("Username"), "username")}${field(t("Password"), "password", "password")}</div>
                <div id="m3u"${hide("m3u")}>${field(t("Playlist address"), "url", "url", "http://…/playlist.m3u")}${field(ts("TV guide address/EPG (optional)", "phone_page"), "epg", "url", ts("Detected from the playlist when empty", "phone_page"))}</div>
                <div id="file"${hide("file")}><label for="m3ufile">${h(t("M3U file"))}</label><input id="m3ufile" type="file" accept=".m3u,.m3u8,.txt">${field(t("TV guide address/EPG (optional)"), "epg_file", "url", "http://…/guide.xml.gz")}</div>
                <div id="stalker"${hide("stalker")}>${field(t("Portal address"), "portal", "url", "http://portal.example/c/")}${field(t("MAC address"), "mac", "text", "00:1A:79:12:34:56")}${field(t("Serial number (optional)"), "sn")}${field(t("Device ID (optional)"), "device_id")}</div>
                ${field(t("Name (optional)"), "name")}
            """
            Form.KEYS -> field("TMDB", "tmdb") + field("OMDb", "omdb") + field("OpenSubtitles", "opensubtitles") + (if (app.tiviate.BuildConfig.SEDATE) field("OpenRouter", "openrouter") else "")
            Form.ORGANISE, Form.SYNC, Form.SERVER -> ""
        }
        val intro = if (form == Form.PLAYLIST) t("Send a playlist to your TV: your provider's login, a playlist link or an M3U file.")
            else t("Send your API keys to your TV. Fields you leave empty stay as they are.")
        return """<!doctype html><html lang="${h(I18n.current)}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${app.tiviate.APP_NAME}</title><style>
:root{color-scheme:dark}body{margin:0;font-family:system-ui,-apple-system,Roboto,sans-serif;background:#0b1220;color:#e8eef7}
main{max-width:520px;margin:0 auto;padding:28px 16px 48px}h1{font-size:24px;margin:0 0 6px}p{color:#9fb0c6;margin:0 0 18px;line-height:1.5}
label{display:block;font-size:14px;color:#9fb0c6;margin:16px 0 6px}
input{width:100%;box-sizing:border-box;padding:13px;border-radius:10px;border:1px solid #2a3a52;background:#121c2e;color:#e8eef7;font-size:16px}
input:focus{outline:2px solid #3fd0e0;border-color:transparent}#code{font-size:24px;letter-spacing:6px;max-width:160px}
.tabs{display:flex;gap:8px;margin-top:20px;flex-wrap:wrap}.tabs label{margin:0;padding:10px 14px;border-radius:999px;background:#121c2e;border:1px solid #2a3a52;color:#e8eef7}
.tabs input{position:absolute;opacity:0;width:1px}.tabs label:has(input:checked){border-color:#3fd0e0;color:#3fd0e0}
button{margin-top:24px;width:100%;padding:15px;border:0;border-radius:12px;background:#3fd0e0;color:#08131f;font-size:17px;font-weight:600}
#status{margin-top:16px;min-height:24px;line-height:1.5}.hide{display:none}
</style></head><body><main><h1>${app.tiviate.APP_NAME}</h1><p>${h(intro)}</p>
<form id="f">${field(t("Code shown on the TV"), "code", "text")}$fields
<button type="submit">${h(t("Send to the TV"))}</button><div id="status" role="status"></div></form></main>
<script>
const $ = id => document.getElementById(id);
const q = new URLSearchParams(location.search); if (q.get('code')) $('code').value = q.get('code');
$('code').setAttribute('inputmode', 'numeric'); $('code').setAttribute('maxlength', '4');
document.querySelectorAll('input[name=type]').forEach(r => r.addEventListener('change', () => {
  for (const id of ['xtream', 'm3u', 'file', 'stalker']) $(id).classList.toggle('hide', id !== r.value);
  // The TV's form follows the kind picked here; only with the whole code, so a half-typed one is never counted as wrong.
  if ($('code').value.trim().length === 4) fetch('/type', { method: 'POST', body: new URLSearchParams({ code: $('code').value.trim(), type: r.value }) }).catch(() => {});
}));
$('f').addEventListener('submit', async e => {
  e.preventDefault();
  const status = $('status');
  const data = new URLSearchParams(new FormData(e.target));
  if (data.get('type') === 'file') {
    const file = $('m3ufile').files[0];
    if (!file) { status.textContent = ${js(t("Choose an M3U file first."))}; return; }
    data.set('m3u', await file.text()); data.set('filename', file.name);
  }
  status.textContent = ${js(t("Sending…"))};
  try {
    const r = await fetch('/send', { method: 'POST', body: data });
    status.textContent = r.ok ? ${js(t("Sent. Look at your TV."))} : r.status === 403 ? ${js(t("Wrong code. Check the code on the TV."))}
      : r.status === 429 ? ${js(t("Too many wrong codes. Wait %d s, then type the new code shown on the TV."))}.replace('%d', (await r.json()).wait) : ${js(ts("The TV couldn't take it. Try again.", "phone_send"))};
  } catch (x) { status.textContent = ${js(t("Couldn't reach the TV. Is the phone on the same Wi-Fi?"))}; }
});
</script></body></html>"""
    }


    /**
     * Sedate TV's sign-in without a known server: the phone sends the server's address to /api with the code. The
     * answer is {"ok":true,"url":"…"} (the link that signs this TV in) or {"ok":false,"error":"…"}; the page then
     * offers the link as a button.
     */
    private fun serverPage(): String {
        fun h(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("<", "\\u003c").replace(">", "\\u003e") + "\""
        return """<!doctype html><html lang="${h(I18n.current)}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${app.tiviate.APP_NAME}</title><style>
:root{color-scheme:dark}body{margin:0;font-family:system-ui,-apple-system,Roboto,sans-serif;background:#10131f;color:#eaf2ff}
main{max-width:520px;margin:0 auto;padding:28px 16px 48px}h1{font-size:24px;margin:0 0 6px}p{color:#a9bbd6;margin:0 0 18px;line-height:1.5}
label{display:block;font-size:14px;color:#a9bbd6;margin:16px 0 6px}
input{width:100%;box-sizing:border-box;padding:13px;border-radius:6px;border:1px solid #2a314a;background:#161a29;color:#eaf2ff;font-size:16px}
input:focus{outline:2px solid #f5b841;border-color:transparent}#code{font-size:24px;letter-spacing:6px;max-width:160px}
button,a.go{display:block;box-sizing:border-box;margin-top:24px;width:100%;padding:15px;border:0;border-radius:6px;background:#f5b841;color:#10131f;font-size:17px;font-weight:600;text-align:center;text-decoration:none}
#status{margin-top:16px;min-height:24px;line-height:1.5}.hide{display:none}
</style></head><body><main><h1>${app.tiviate.APP_NAME}</h1><p>${h(t("Type the address of your Sedate TV server. Then you sign in on this phone."))}</p>
<form id="f"><label for="code">${h(t("Code shown on the TV"))}</label><input id="code" name="code" type="text" autocomplete="off" inputmode="numeric" maxlength="4">
<label for="address">${h(t("Server address"))}</label><input id="address" name="address" type="text" placeholder="tv.example.com" autocomplete="off" autocapitalize="off" spellcheck="false" inputmode="url">
<button id="go" type="submit">${h(t("Continue"))}</button><a id="next" class="go hide" rel="noopener"></a><div id="status" role="status"></div></form></main>
<script>
const $ = id => document.getElementById(id);
const q = new URLSearchParams(location.search); if (q.get('code')) $('code').value = q.get('code');
$('f').addEventListener('submit', async e => {
  e.preventDefault();
  const status = $('status'); status.textContent = ${js(t("Checking the server…"))};
  try {
    const r = await fetch('/api', { method: 'POST', body: new URLSearchParams({ code: $('code').value.trim(), address: $('address').value.trim() }) });
    if (r.status === 403) { status.textContent = ${js(t("Wrong code. Check the code on the TV."))}; return; }
    if (r.status === 429) { status.textContent = ${js(t("Too many wrong codes. Wait %d s, then type the new code shown on the TV."))}.replace('%d', (await r.json()).wait); return; }
    const a = await r.json();
    if (a.ok && /^https?:\/\//.test(a.url)) {
      status.textContent = ${js(t("The server is ready. Continue on this phone."))};
      const n = $('next'); n.textContent = ${js(t("Continue to sign in"))}; n.href = a.url; n.classList.remove('hide'); $('go').classList.add('hide');
    } else status.textContent = a.error || ${js(t("The TV couldn't take it. Try again."))};
  } catch (x) { status.textContent = ${js(t("Couldn't reach the TV. Is the phone on the same Wi-Fi?"))}; }
});
</script></body></html>"""
    }

    /**
     * Organise from your phone: groups (show or hide, rename, move) with their channels (show or hide, rename,
     * favourite), and a backup to the phone or back from it. Everything goes through /api with the code.
     */
    private fun organiserPage(): String {
        fun h(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("<", "\\u003c").replace(">", "\\u003e") + "\""
        return """<!doctype html><html lang="${h(I18n.current)}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${app.tiviate.APP_NAME}</title><style>
:root{color-scheme:dark}body{margin:0;font-family:system-ui,-apple-system,Roboto,sans-serif;background:#0b1220;color:#e8eef7}
main{max-width:640px;margin:0 auto;padding:24px 14px 48px}h1{font-size:24px;margin:0 0 6px}h2{font-size:18px;margin:28px 0 8px}p{color:#9fb0c6;margin:0 0 14px;line-height:1.5}
input{box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #2a3a52;background:#121c2e;color:#e8eef7;font-size:16px}
button{padding:9px 12px;border:1px solid #2a3a52;border-radius:9px;background:#121c2e;color:#e8eef7;font-size:14px}
button.main{background:#3fd0e0;color:#08131f;border:0;font-weight:600;padding:12px 18px}
.row{display:flex;align-items:center;gap:6px;padding:10px 0;border-bottom:1px solid #1c2940;flex-wrap:wrap}.row .name{flex:1;min-width:140px}
.off .name{color:#6b7c93;text-decoration:line-through}.count{color:#9fb0c6;font-size:13px}.channels{margin:0 0 6px 14px}.hide{display:none}#status{min-height:22px;color:#3fd0e0}
</style></head><body><main><h1>${app.tiviate.APP_NAME}</h1><p>${h(t("Organise this TV's channels and groups from your phone, or copy its setup to another TV."))}</p>
<div id="login"><input id="code" inputmode="numeric" maxlength="4" placeholder="${h(t("Code shown on the TV"))}"> <button class="main" id="open">${h(t("Open"))}</button></div>
<div id="status" role="status"></div>
<div id="app" class="hide"><h2>${h(t("Groups"))}</h2><div id="groups"></div>
<h2>${h(t("TV guide"))}</h2><p>${h(t("Add a guide (XMLTV) link to the TV."))}</p>
<input id="guide" type="url" placeholder="https://…/guide.xml.gz" style="width:100%"> <button id="addGuide">${h(t("Add"))}</button>
<h2>${h(t("Backup"))}</h2><p>${h(t("Copy this TV's setup to another TV: download the backup here, then restore it there."))}</p>
<button id="backup">${h(t("Download backup"))}</button> <label><button id="restorePick">${h(t("Restore a backup"))}</button><input id="restoreFile" type="file" accept=".json,application/json" class="hide"></label></div>
</main><script>
const $ = id => document.getElementById(id);
let code = new URLSearchParams(location.search).get('code') || '';
const say = s => $('status').textContent = s;
async function api(action, extra) {
  const r = await fetch('/api', { method: 'POST', body: new URLSearchParams(Object.assign({ code, action }, extra || {})) });
  if (r.status === 403 || r.status === 429) {
    const text = r.status === 429 ? ${js(t("Too many wrong codes. Wait %d s, then type the new code shown on the TV."))}.replace('%d', (await r.json()).wait) : ${js(t("Wrong code. Check the code on the TV."))};
    $('app').classList.add('hide'); $('login').classList.remove('hide'); say(text); throw 0;
  }
  return r.json();
}
function button(label, onClick) { const b = document.createElement('button'); b.textContent = label; b.onclick = onClick; return b; }
async function groups() {
  const list = (await api('groups')).groups; const box = $('groups'); box.textContent = '';
  for (const g of list) {
    const row = document.createElement('div'); row.className = 'row' + (g.hidden ? ' off' : '');
    const name = document.createElement('span'); name.className = 'name'; name.textContent = g.label + ' '; 
    const count = document.createElement('span'); count.className = 'count'; count.textContent = g.count; name.append(count);
    const channels = document.createElement('div'); channels.className = 'channels hide';
    row.append(name,
      button(g.hidden ? ${js(t("Show"))} : ${js(t("Hide"))}, async () => { await api('hideGroup', { name: g.name, hidden: g.hidden ? '0' : '1' }); groups(); }),
      button(${js(t("Rename"))}, async () => { const n = prompt(${js(t("Group name"))}, g.label); if (n !== null) { await api('renameGroup', { name: g.name, label: n }); groups(); } }),
      button('▲', async () => { await api('moveGroup', { name: g.name, by: '-1' }); groups(); }),
      button('▼', async () => { await api('moveGroup', { name: g.name, by: '1' }); groups(); }),
      button(${js(t("Channels"))}, async () => { channels.classList.toggle('hide'); if (!channels.classList.contains('hide')) showChannels(g.name, channels); }));
    box.append(row, channels);
  }
}
async function showChannels(group, box) {
  const list = (await api('channels', { group })).channels; box.textContent = '';
  for (const c of list) {
    const row = document.createElement('div'); row.className = 'row' + (c.hidden ? ' off' : '');
    const name = document.createElement('span'); name.className = 'name'; name.textContent = c.name;
    row.append(name,
      button(c.hidden ? ${js(t("Show"))} : ${js(t("Hide"))}, async () => { await api('hideChannel', { key: c.key, hidden: c.hidden ? '0' : '1' }); showChannels(group, box); }),
      button(${js(t("Rename"))}, async () => { const n = prompt(${js(t("Channel name"))}, c.name); if (n !== null) { await api('renameChannel', { key: c.key, name: n }); showChannels(group, box); } }),
      button(c.favorite ? '★' : '☆', async () => { await api('favorite', { key: c.key }); showChannels(group, box); }));
    box.append(row);
  }
}
async function open() {
  if (!code) code = $('code').value.trim();
  try { await groups(); $('login').classList.add('hide'); $('app').classList.remove('hide'); say(''); } catch (x) { if (x !== 0) say(${js(t("Couldn't reach the TV. Is the phone on the same Wi-Fi?"))}); code = ''; }
}
$('open').onclick = () => { code = $('code').value.trim(); open(); };
$('backup').onclick = async () => {
  const text = JSON.stringify(await api('backup'));
  const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([text], { type: 'application/json' })); a.download = '${app.tiviate.DATA_NAME.lowercase()}-backup.json'; a.click();
};
$('addGuide').onclick = async () => {
  const url = $('guide').value.trim(); if (!url) return;
  const r = await api('addGuide', { url });
  say(r.ok ? ${js(t("Guide link added. It loads with the next guide update."))} : ${js(t("Only web links (http or https) can be added."))});
  if (r.ok) $('guide').value = '';
};
$('restorePick').onclick = () => $('restoreFile').click();
$('restoreFile').onchange = async e => {
  const file = e.target.files[0]; if (!file) return;
  if (!confirm(${js(t("This replaces everything on this TV with the backup. Go on?"))})) return;
  const r = await api('restore', { json: await file.text() });
  say(r.ok ? ${js(t("Restored. The playlists load again on the TV."))} : ${js(t("The TV couldn't take it. Try again."))});
};
if (code) open();
</script></body></html>"""
    }

    companion object {
        /** The kinds of playlist the phone's page offers, as it names them. */
        val TYPES = setOf("xtream", "m3u", "file", "stalker")
        private const val JSON = "application/json"
        /** The name of each request's thread (tests find them by it). */
        internal const val CLIENT_THREAD = "phone-link-client"
        /** Requests served at once; more are closed straight away (a phone sends one or two at a time). */
        internal const val MAX_CLIENTS = 8
        private const val FIRST_BUFFER = 64 * 1024
        private const val HEADER_TIMEOUT_MS = 10_000L
        private const val MIN_BODY_TIMEOUT_MS = 30_000L
        /** Bytes a second a body must at least arrive at: a 40 MB playlist may take about 13 minutes. */
        private const val MIN_BODY_RATE = 50_000L
        private const val MAX_HEADER_LINES = 64
        /** Bodies above this are read one at a time (see [largeBodies]); a code or a page's question is far smaller. */
        private const val LARGE_BODY = 1024 * 1024
        /** "Busy, try again in a second", for requests past [MAX_CLIENTS] or a second large body. */
        private val BUSY = ("HTTP/1.1 503 Service Unavailable\r\nContent-Type: $JSON\r\nContent-Length: 12\r\nRetry-After: 1\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n{\"ok\":false}").toByteArray()
        /** Big enough for an M3U with tens of thousands of channels. */
        private const val MAX_BODY = 40 * 1024 * 1024
        private const val MAX_WRONG = 5
        private const val FIRST_LOCK_MS = 30_000L
        private const val MAX_LOCK_MS = 3_600_000L
        private const val MAX_ACCEPT_FAILURES = 20
        private const val CHECK_MS = 1_500
        private const val START_BUDGET_MS = 3_000L
        private const val TLS_HANDSHAKE = 22

        fun parseForm(body: String): Map<String, String> = body.split('&').filter { it.isNotEmpty() }.associate { pair ->
            val i = pair.indexOf('=')
            val key = if (i < 0) pair else pair.substring(0, i)
            val value = if (i < 0) "" else pair.substring(i + 1)
            URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
        }

        /** The first address a phone on the home network can open, by interface names alone; [PhoneAddress] says how it is chosen. */
        fun localAddress(): String? = PhoneAddress.find(null).hosts.firstOrNull()
    }
}
