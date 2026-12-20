package app.tiviate.diag

import java.security.MessageDigest
import java.util.Locale

/**
 * Sedate TV (playback-diag): what a record keeps of a link and of an error, and nothing more. Pure, so the JVM tests prove
 * that no address, path, query, login or token gets through.
 */
object Redact {
    /** The scheme alone ("http", "udp", "stalker"); null when the text has none. */
    fun scheme(url: String): String? =
        Regex("""^([a-zA-Z][a-zA-Z0-9+.-]{0,15}):""").find(url.trim())?.groupValues?.get(1)?.lowercase(Locale.ROOT)

    /**
     * Six letters and digits made from the link's server (name and port, without any login) and [secret], a random value
     * kept in this box's private folder: the same server always gives the same code on this box, and the code cannot be
     * turned back into the server's name, here or anywhere else. Null for a link with no server (a file).
     */
    fun serverTag(url: String, secret: String): String? {
        val host = server(url) ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest("$secret|$host".toByteArray(Charsets.UTF_8))
        return digest.take(3).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }

    /** The server part of [url], lower case, with no login: "host:port". */
    internal fun server(url: String): String? {
        val afterScheme = url.trim().substringAfter("://", "").ifEmpty { return null }
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
        return authority.lowercase(Locale.ROOT).ifBlank { null }
    }

    private val LINK = Regex("""\b[a-zA-Z][a-zA-Z0-9+.-]*://\S*""")
    private val SECRET = Regex("""(?i)\b(user(?:name)?|pass(?:word)?|mac|token|key|auth|sig(?:nature)?|session)\s*[=:]\s*[^&\s,;)"']+""")
    /** "user jdoe", "login jdoe": a provider's own wording can name the account without "=". */
    private val USER_WORD = Regex("""(?i)\b(user(?:name)?|login)\s+(?!=|:)([^\s,;)"']+)""")
    private val IP = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?\b""")
    private val HOST_PORT = Regex("""\b[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+:\d{2,5}\b""")

    /** An error for a record: links, server addresses and login-like values taken out, one line, at most [max] characters. */
    fun text(s: String?, max: Int = 120): String? {
        if (s.isNullOrBlank()) return null
        val clean = s.replace(LINK, "(link)").replace(SECRET) { it.groupValues[1] + "=(hidden)" }.replace(USER_WORD) { it.groupValues[1] + " (hidden)" }.replace(IP, "(server)").replace(HOST_PORT, "(server)")
            .replace(Regex("""\s+"""), " ").trim()
        return if (clean.length <= max) clean else clean.take(max - 3).trimEnd() + "..."
    }
}
