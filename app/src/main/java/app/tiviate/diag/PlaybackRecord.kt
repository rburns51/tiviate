package app.tiviate.diag

/**
 * Sedate TV (playback-diag): one playback start, kept on this box only (see [RecordStore]). Nothing here is ever sent by
 * itself; "Send logs" adds a copy when the viewer shares the log.
 *
 * Privacy: a record never holds a stream address, a path, a query, a login or a token. The link is kept only as its
 * scheme and [linkTag], a short code made from the server's name with a secret that never leaves the box, so two records
 * on the same server can be told apart and nothing else can be learnt from it. [errorText] goes through [Redact.text].
 */
data class PlaybackRecord(
    /** When the start was asked for (wall clock). */
    val atMs: Long,
    val kind: Kind,
    /** The channel's name and number as the list shows them; null for a film or a recording. */
    val channel: String? = null,
    val number: Int? = null,
    /** The channel's playlist and its key in that playlist (no address): for "Test This Channel" from this record. */
    val playlistId: Long? = null,
    val channelKey: String? = null,
    /** Multi-view: which tile (1 to 9); null for the main player. */
    val tile: Int? = null,
    /** The link's scheme only ("http", "https", "udp", "stalker", "file"...). */
    val scheme: String? = null,
    /** A short code for the link's server (see [Redact.serverTag]). */
    val linkTag: String? = null,
    val container: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val frameRate: Float? = null,
    /** Interlaced (true), progressive (false), or not known (null; Media3 does not say for most streams). */
    val interlaced: Boolean? = null,
    /** The stream's own declared bitrate, or else the one measured from the bytes received; kbit/s. */
    val bitrateKbps: Int? = null,
    val bitrateMeasured: Boolean = false,
    val decoder: String? = null,
    /** True: hardware; false: software; null: not known (no video decoder was set up). */
    val hardware: Boolean? = null,
    val decoderReason: DecoderReason? = null,
    /** The automatic switch to the software decoder after a frozen picture happened during this start. */
    val fellBack: Boolean = false,
    val tunnelling: Boolean = false,
    /** "Match TV refresh rate to video": OFF, SEAMLESS or ALWAYS. */
    val frameRateMatch: String? = null,
    val rewind: Boolean = false,
    val catchUp: Boolean = false,
    /** Milliseconds from the start to the first bytes, the first picture and the first sound; null: never. */
    val firstDataMs: Long? = null,
    val firstPictureMs: Long? = null,
    val firstSoundMs: Long? = null,
    /** The stream has no video track: no picture was expected (a radio channel). */
    val audioOnly: Boolean = false,
    val bufferedAtPictureMs: Long? = null,
    val droppedFrames: Int = 0,
    val renderedFrames: Int = 0,
    val rebuffers: Int = 0,
    val rebufferMs: Long = 0,
    val reconnects: Int = 0,
    /** Plain reasons, comma separated ("no data, stream ended"). */
    val reconnectReasons: String? = null,
    val ended: Ended = Ended.STOPPED,
    val errorText: String? = null,
    /** Time actually playing (not paused, not loading). */
    val playedMs: Long = 0,
    /** From the start to the end of this record. */
    val totalMs: Long = 0,
) {
    enum class Kind { LIVE, CATCH_UP, RECORDING, FILM, TILE }

    enum class Ended {
        /** Another channel or item was started. */
        CHANNEL_CHANGED,
        /** The viewer stopped it (Stop, Back to a screen without video, the sleep timer...). */
        STOPPED,
        /** The app left the screen. */
        BACKGROUND,
        /** It ended in an error (the error card, or it went over to another source). */
        ERROR,
        /** The app closed or restarted while it played (found at the next start). */
        APP_CLOSED,
    }

    val key: String get() = "$atMs|${tile ?: 0}"
}

/** Why the video decoder in use was chosen. Other code (a dropped-frame switch) can answer through [DecoderChoiceInfo]. */
enum class DecoderReason { DEFAULT, PREFERENCE, FALLBACK, REMEMBERED }

/**
 * Sedate TV (playback-diag): "which decoder is in use and why", asked by the records when a video decoder is set up.
 * Media3Engine answers it; another rule that changes the decoder (for example a switch after dropped frames) can answer
 * [DecoderReason.FALLBACK] through the same call when the branches are joined.
 */
fun interface DecoderChoiceInfo {
    fun decoderReason(): DecoderReason
}

/**
 * Records as one line of flat JSON each (strings, numbers, true/false, null). Written and read here, without org.json,
 * so a half-written or damaged line is simply skipped.
 */
object RecordCodec {
    fun encode(r: PlaybackRecord): String = buildString {
        append('{')
        var first = true
        fun put(name: String, value: Any?) {
            if (value == null) return
            if (!first) append(',')
            first = false
            append('"').append(name).append("\":")
            when (value) {
                is String -> appendQuoted(value)
                is Boolean, is Int, is Long -> append(value.toString())
                is Float -> append(if (value.isFinite()) value.toString() else "null")
                else -> appendQuoted(value.toString())
            }
        }
        put("v", 1)
        put("at", r.atMs); put("kind", r.kind.name); put("ch", r.channel); put("num", r.number); put("pl", r.playlistId); put("key", r.channelKey)
        put("tile", r.tile); put("scheme", r.scheme); put("host", r.linkTag); put("cont", r.container); put("vc", r.videoCodec); put("ac", r.audioCodec)
        put("w", r.width); put("h", r.height); put("fps", r.frameRate); put("il", r.interlaced); put("kbps", r.bitrateKbps); put("kbpsM", r.bitrateMeasured.takeIf { it })
        put("dec", r.decoder); put("hw", r.hardware); put("why", r.decoderReason?.name); put("fb", r.fellBack.takeIf { it }); put("tun", r.tunnelling.takeIf { it })
        put("afr", r.frameRateMatch); put("rw", r.rewind.takeIf { it }); put("cu", r.catchUp.takeIf { it })
        put("data", r.firstDataMs); put("pic", r.firstPictureMs); put("snd", r.firstSoundMs); put("ao", r.audioOnly.takeIf { it }); put("buf", r.bufferedAtPictureMs)
        put("drop", r.droppedFrames); put("rend", r.renderedFrames); put("rb", r.rebuffers); put("rbMs", r.rebufferMs)
        put("rc", r.reconnects); put("rcWhy", r.reconnectReasons); put("end", r.ended.name); put("err", r.errorText); put("played", r.playedMs); put("total", r.totalMs)
        append('}')
    }

    /** Null for anything that is not a whole record (a line cut off by a kill, a damaged file). */
    fun decode(line: String): PlaybackRecord? = runCatching {
        val m = FlatJson.parse(line) ?: return null
        fun s(k: String) = m[k] as? String
        fun l(k: String) = (m[k] as? Number)?.toLong()
        fun i(k: String) = (m[k] as? Number)?.toInt()
        fun b(k: String) = m[k] as? Boolean
        PlaybackRecord(
            atMs = l("at") ?: return null,
            kind = s("kind")?.let { k -> PlaybackRecord.Kind.entries.firstOrNull { it.name == k } } ?: return null,
            channel = s("ch"), number = i("num"), playlistId = l("pl"), channelKey = s("key"), tile = i("tile"),
            scheme = s("scheme"), linkTag = s("host"), container = s("cont"), videoCodec = s("vc"), audioCodec = s("ac"),
            width = i("w"), height = i("h"), frameRate = (m["fps"] as? Number)?.toFloat(), interlaced = b("il"),
            bitrateKbps = i("kbps"), bitrateMeasured = b("kbpsM") == true, decoder = s("dec"), hardware = b("hw"),
            decoderReason = s("why")?.let { k -> DecoderReason.entries.firstOrNull { it.name == k } }, fellBack = b("fb") == true,
            tunnelling = b("tun") == true, frameRateMatch = s("afr"), rewind = b("rw") == true, catchUp = b("cu") == true,
            firstDataMs = l("data"), firstPictureMs = l("pic"), firstSoundMs = l("snd"), audioOnly = b("ao") == true, bufferedAtPictureMs = l("buf"),
            droppedFrames = i("drop") ?: 0, renderedFrames = i("rend") ?: 0, rebuffers = i("rb") ?: 0, rebufferMs = l("rbMs") ?: 0,
            reconnects = i("rc") ?: 0, reconnectReasons = s("rcWhy"),
            ended = s("end")?.let { k -> PlaybackRecord.Ended.entries.firstOrNull { it.name == k } } ?: PlaybackRecord.Ended.STOPPED,
            errorText = s("err"), playedMs = l("played") ?: 0, totalMs = l("total") ?: 0,
        )
    }.getOrNull()

    private fun StringBuilder.appendQuoted(s: String) {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", c.code))
            else -> append(c)
        }
        append('"')
    }
}

/** A reader for one flat JSON object (no nesting): string, number, true, false, null. Null when the text is not one. */
internal object FlatJson {
    fun parse(text: String): Map<String, Any?>? {
        val p = Reader(text.trim())
        return runCatching {
            val out = HashMap<String, Any?>()
            p.expect('{')
            p.skipSpace()
            if (p.peek() == '}') { p.next(); return@runCatching out.takeIf { p.atEnd() } }
            while (true) {
                p.skipSpace()
                val name = p.string()
                p.skipSpace(); p.expect(':'); p.skipSpace()
                out[name] = p.value()
                p.skipSpace()
                when (p.next()) {
                    ',' -> continue
                    '}' -> break
                    else -> error("bad object")
                }
            }
            if (!p.atEnd()) error("trailing text")
            out
        }.getOrNull()
    }

    private class Reader(val s: String) {
        var i = 0
        fun atEnd() = i >= s.length
        fun peek(): Char = if (i < s.length) s[i] else error("end")
        fun next(): Char = peek().also { i++ }
        fun expect(c: Char) { if (next() != c) error("expected $c") }
        fun skipSpace() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                val c = next()
                when (c) {
                    '"' -> return b.toString()
                    '\\' -> when (val e = next()) {
                        'n' -> b.append('\n'); 'r' -> b.append('\r'); 't' -> b.append('\t')
                        'u' -> { b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> b.append(e)
                    }
                    else -> b.append(c)
                }
            }
        }
        fun value(): Any? = when (peek()) {
            '"' -> string()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> number()
        }
        fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) error("bad word"); i += w.length; return v }
        fun number(): Number {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(start, i)
            if (t.isEmpty()) error("no value")
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLong()
        }
    }
}
