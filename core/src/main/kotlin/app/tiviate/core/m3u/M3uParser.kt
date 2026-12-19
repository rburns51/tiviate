package app.tiviate.core.m3u

import okio.BufferedSource

/**
 * Streaming M3U/M3U8 playlist parser. Reads one line at a time, so memory use is
 * independent of playlist size. Malformed entries are skipped and counted.
 */
object M3uParser {
    /** A stream link on its own line: a scheme, "://", no spaces (so HTML and other text are not channels). */
    private val BARE_URL = Regex("""^[A-Za-z][A-Za-z0-9+.-]*://\S+$""")


    private val EPG_HEADER_KEYS = listOf("url-tvg", "x-tvg-url", "tvg-url")

    fun parse(
        source: BufferedSource,
        onHeader: (M3uHeader) -> Unit = {},
        onEntry: (M3uEntry) -> Unit,
    ): M3uStats {
        var pending: Pending? = null
        val kodiBefore = HashMap<String, String>() // #KODIPROP lines before the next #EXTINF
        val httpBefore = LinkedHashMap<String, String>() // #EXTHTTP lines before the next #EXTINF
        var entries = 0
        var skipped = 0
        var firstLine = true
        var header = emptyMap<String, String>()
        // A document that opens with text (an "account expired" or log-in page, HTML, JSON) is not a list of links:
        // a link alone on one of its lines ("Renew here:" then the address) must not become the only channel,
        // which would replace every channel of the playlist. #EXTINF entries still count (a server warning
        // printed above a real playlist).
        var startsWithText: Boolean? = null

        while (true) {
            var line = source.readUtf8Line() ?: break
            if (firstLine) {
                line = line.removePrefix("﻿")
                firstLine = false
            }
            line = line.trim()
            if (line.isEmpty()) continue
            if (startsWithText == null) startsWithText = !line.startsWith("#") && !BARE_URL.matches(line)

            when {
                line.startsWith("#EXTM3U") -> parseHeader(line.removePrefix("#EXTM3U")).let { header = it.attrs; onHeader(it) }
                line.startsWith("#EXTINF:") -> {
                    if (pending != null) skipped++
                    pending = parseExtinf(line.removePrefix("#EXTINF:")).also {
                        it.kodi.putAll(kodiBefore); kodiBefore.clear()
                        it.headers.putAll(httpBefore); httpBefore.clear()
                    }
                }
                // Request headers as JSON (TiviMate and others): {"cookie":"…","User-Agent":"…"}.
                line.startsWith("#EXTHTTP:") -> (pending?.headers ?: httpBefore).putAll(jsonStrings(line.removePrefix("#EXTHTTP:")))
                // Kodi properties (DRM, manifest type) come just before or just after #EXTINF.
                line.startsWith("#KODIPROP:") -> {
                    val prop = line.removePrefix("#KODIPROP:")
                    val eq = prop.indexOf('=')
                    if (eq > 0) (pending?.kodi ?: kodiBefore)[prop.substring(0, eq).trim().lowercase()] = prop.substring(eq + 1).trim()
                }
                line.startsWith("#EXTGRP:") -> pending?.extGroup = line.removePrefix("#EXTGRP:").trim().ifEmpty { null }
                line.startsWith("#EXTVLCOPT:") -> pending?.let { applyVlcOpt(it, line.removePrefix("#EXTVLCOPT:")) }
                line.startsWith("#") -> Unit // Other directives are not used.
                // A line without #EXTINF counts only if it is a link: an HTML error page or other text served
                // instead of the playlist must not turn into "channels".
                pending == null && (startsWithText == true || !BARE_URL.matches(line)) -> skipped++
                else -> {
                    onEntry((pending ?: Pending.forBareUrl(line).also { it.kodi.putAll(kodiBefore); it.headers.putAll(httpBefore) }).toEntry(line, header))
                    kodiBefore.clear()
                    httpBefore.clear()
                    entries++
                    pending = null
                }
            }
        }
        if (pending != null) skipped++
        return M3uStats(entries = entries, skipped = skipped)
    }

    private fun parseHeader(rest: String): M3uHeader {
        val attrs = parseAttributes(rest)
        val epgUrls = EPG_HEADER_KEYS
            .mapNotNull { attrs[it] }
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        return M3uHeader(epgUrls, attrs)
    }

    private fun parseExtinf(body: String): Pending {
        val comma = firstUnquotedComma(body)
        val attrSection = if (comma >= 0) body.substring(0, comma) else body
        val title = if (comma >= 0) body.substring(comma + 1).trim() else ""
        // The first token of the attribute section is the duration (e.g. "-1"); attributes follow it.
        val afterDuration = attrSection.trimStart().let { s ->
            val ws = s.indexOfFirst { it.isWhitespace() }
            if (ws < 0) "" else s.substring(ws)
        }
        return Pending(title = title, attrs = parseAttributes(afterDuration))
    }

    private fun firstUnquotedComma(s: String): Int {
        var quote: Char? = null
        for (i in s.indices) {
            val c = s[i]
            when {
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == ',' -> return i
            }
        }
        return -1
    }

    /** Parses `key="v"`, `key='v'` and `key=v` pairs. Keys are lower-cased. */
    internal fun parseAttributes(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var i = 0
        val n = s.length
        while (i < n) {
            while (i < n && s[i].isWhitespace()) i++
            val keyStart = i
            while (i < n && s[i] != '=' && !s[i].isWhitespace()) i++
            if (i >= n || s[i] != '=') {
                // Token without a value (stray word) — skip it.
                while (i < n && !s[i].isWhitespace()) i++
                continue
            }
            val key = s.substring(keyStart, i).lowercase()
            i++ // '='
            val value: String
            if (i < n && (s[i] == '"' || s[i] == '\'')) {
                val q = s[i++]
                val start = i
                while (i < n && s[i] != q) i++
                value = s.substring(start, i)
                if (i < n) i++ // closing quote
            } else {
                val start = i
                while (i < n && !s[i].isWhitespace()) i++
                value = s.substring(start, i)
            }
            if (key.isNotEmpty()) out[key] = value.trim()
        }
        return out
    }

    private fun applyVlcOpt(p: Pending, opt: String) {
        val eq = opt.indexOf('=')
        if (eq <= 0) return
        val key = opt.substring(0, eq).trim().lowercase()
        val value = opt.substring(eq + 1).trim().ifEmpty { return }
        when (key) {
            "http-user-agent" -> p.userAgent = value
            "http-referrer", "http-referer" -> p.referrer = value
        }
    }

    private class Pending(val title: String, val attrs: Map<String, String>) {
        var extGroup: String? = null
        var userAgent: String? = null
        var referrer: String? = null
        /** `#KODIPROP` properties, lowercased keys. */
        val kodi = HashMap<String, String>()
        /** `#EXTHTTP` request headers, as named. */
        val headers = LinkedHashMap<String, String>()

        fun attr(key: String): String? = attrs[key]?.takeIf { it.isNotBlank() }

        /** `drm_legacy=keysystem|license…` (newer Kodi) or `license_type` + `license_key`. */
        private fun drm(): Pair<String?, String?> {
            kodi["inputstream.adaptive.drm_legacy"]?.let { legacy ->
                return app.tiviate.core.drm.Drm.scheme(legacy.substringBefore('|')) to legacy.substringAfter('|', "").ifBlank { null }
            }
            val scheme = app.tiviate.core.drm.Drm.scheme(kodi["inputstream.adaptive.license_type"])
            return scheme to kodi["inputstream.adaptive.license_key"]?.ifBlank { null }?.takeIf { scheme != null }
        }

        fun toEntry(line: String, header: Map<String, String> = emptyMap()): M3uEntry {
            // Kodi-style headers after the link: link|User-Agent=…&Cookie=…
            val url = line.substringBefore('|')
            val all = LinkedHashMap(headers).apply {
                // Kodi's inputstream.adaptive headers, written like the part after a link's "|".
                listOf("manifest_headers", "stream_headers").forEach { kodi["inputstream.adaptive.$it"]?.let { h -> putAll(pipeHeaders(h)) } }
                putAll(pipeHeaders(line.substringAfter('|', "")))
            }
            fun take(vararg names: String) = all.keys.firstOrNull { k -> names.any { it.equals(k, ignoreCase = true) } }?.let { all.remove(it) }?.ifBlank { null }
            val headerAgent = take("User-Agent")
            val headerReferrer = take("Referer", "Referrer")
            val tvgName = attr("tvg-name")
            // Archive: the channel's own attributes, else the playlist's (#EXTM3U line). tvg-rec and timeshift give
            // the days other players read; days without a type leave the type to the link ("auto").
            fun fromHeader(key: String) = header[key]?.takeIf { it.isNotBlank() }
            val ownDays = attr("catchup-days") ?: attr("tvg-rec") ?: attr("timeshift")
            val days = (ownDays ?: fromHeader("catchup-days") ?: fromHeader("tvg-rec") ?: fromHeader("timeshift"))?.toIntOrNull()
            val ownType = attr("catchup") ?: attr("catchup-type")
            val noArchive = ownType == null && ownDays?.toIntOrNull() == 0 // the playlist's archive, but not on this channel
            val source = (attr("catchup-source") ?: fromHeader("catchup-source")).takeIf { !noArchive }
            val type = when {
                noArchive -> null
                ownType != null -> ownType
                else -> fromHeader("catchup") ?: fromHeader("catchup-type") ?: "auto".takeIf { source == null && (days ?: 0) > 0 }
            }
            val name = title.ifEmpty { tvgName ?: nameFromUrl(url) }
            return M3uEntry(
                name = name,
                url = url,
                tvgId = attr("tvg-id"),
                tvgName = tvgName,
                tvgLogo = attr("tvg-logo") ?: attr("logo"),
                groupTitle = attr("group-title") ?: extGroup,
                tvgChno = attr("tvg-chno")?.toIntOrNull() ?: attr("channel-number")?.toIntOrNull(),
                catchup = type,
                catchupSource = source,
                catchupDays = days,
                userAgent = userAgent ?: headerAgent ?: attr("user-agent") ?: attr("http-user-agent"),
                referrer = referrer ?: headerReferrer ?: attr("http-referrer") ?: attr("referrer"),
                attrs = attrs,
                drmScheme = drm().first,
                drmLicense = drm().second,
                manifestType = kodi["inputstream.adaptive.manifest_type"]?.lowercase()?.ifBlank { null },
                headers = all,
            )
        }

        companion object {
            fun forBareUrl(url: String) = Pending(title = "", attrs = emptyMap())
        }
    }

    // shortcut: flat {"name":"value"} objects only (what #EXTHTTP holds); no \u escapes or nesting, a JSON library if lists need them.
    private val JSON_PAIR = Regex(""""((?:[^"\\]|\\.)*)"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val JSON_ESCAPE = Regex("""\\(.)""")

    internal fun jsonStrings(json: String): Map<String, String> = JSON_PAIR.findAll(json).associate { m ->
        fun unescape(s: String) = JSON_ESCAPE.replace(s) { e -> when (val c = e.groupValues[1]) { "n", "r", "t" -> " "; else -> c } }
        unescape(m.groupValues[1]) to unescape(m.groupValues[2])
    }.filterKeys { it.isNotBlank() }

    /** `Name=value&Other=value`, values percent-encoded as Kodi writes them (a "+" stays a "+"). */
    internal fun pipeHeaders(s: String): Map<String, String> = s.split('&').mapNotNull { pair ->
        val eq = pair.indexOf('=').takeIf { it > 0 } ?: return@mapNotNull null
        val value = pair.substring(eq + 1).let { v -> runCatching { java.net.URLDecoder.decode(v.replace("+", "%2B"), "UTF-8") }.getOrDefault(v) }
        pair.substring(0, eq).trim() to value
    }.filter { it.first.isNotEmpty() }.toMap()

    private fun nameFromUrl(url: String): String =
        url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifEmpty { url }
}
