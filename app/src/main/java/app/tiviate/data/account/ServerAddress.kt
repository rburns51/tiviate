package app.tiviate.data.account

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The address of a Sedate TV account server, as a person types it. Anything without a scheme is taken as https, and
 * plain http is accepted only for this device or the home network (a private address, localhost, a .local name):
 * the sign-in carries a device token, so it must not cross the internet unencrypted.
 */
object ServerAddress {
    enum class Problem { EMPTY, INVALID, INSECURE }

    sealed interface Result {
        /** [url] is normalised: scheme and host in lower case, no trailing slash, no query or fragment. */
        data class Ok(val url: String) : Result
        data class Bad(val problem: Problem) : Result
    }

    fun parse(input: String): Result {
        val typed = input.trim()
        if (typed.isEmpty()) return Result.Bad(Problem.EMPTY)
        if (typed.any { it.isWhitespace() || it.isISOControl() }) return Result.Bad(Problem.INVALID)
        val withScheme = if ("://" in typed) typed else "https://$typed"
        val url = withScheme.toHttpUrlOrNull() ?: return Result.Bad(Problem.INVALID)
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return Result.Bad(Problem.INVALID)
        if (url.scheme == "http" && !isPrivateHost(url.host)) return Result.Bad(Problem.INSECURE)
        return Result.Ok(normalised(url))
    }

    /** Scheme, host, a non-default port and the path without its closing slash. */
    private fun normalised(url: HttpUrl): String {
        val host = if (':' in url.host) "[${url.host}]" else url.host
        val port = if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"
        val path = url.encodedPath.trimEnd('/')
        return "${url.scheme}://$host$port$path"
    }

    /** The host part of a normalised address, for showing ("tv.example.com"). */
    fun display(url: String): String = url.substringAfter("://").trimEnd('/')

    /** True for localhost, a loopback, link-local or private-range address, and .local names. */
    fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")) return true
        val v4 = IPV4.matchEntire(h)
        if (v4 != null) {
            val p = v4.groupValues.drop(1).map { it.toInt() }
            if (p.any { it > 255 }) return false
            return p[0] == 10 || p[0] == 127 || (p[0] == 169 && p[1] == 254) ||
                (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
        }
        if (':' in h) return h == "::1" || h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80")
        return false
    }

    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")
}
