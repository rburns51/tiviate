package app.tiviate.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate playback-diag: no address, path, login or token gets into a record, its file line, or the shared log. */
class PrivacyTest {
    private val secret = "0123456789abcdef0123456789abcdef"
    private val links = listOf(
        "http://jdoe:hunter2@line.example-iptv.test:8080/live/jdoe/hunter2/1234.ts?token=abc123SECRET",
        "https://cdn.example-iptv.test/hls/1234/index.m3u8?auth=SECRETAUTH&sig=SECRETSIG",
        "udp://@239.1.2.3:1234",
        "stalker://portal.example-iptv.test/c/?mac=00:1A:79:12:34:56",
    )
    private val forbidden = listOf("jdoe", "hunter2", "example-iptv", "line.", "cdn.", "1234.ts", "index.m3u8", "abc123SECRET", "SECRETAUTH", "SECRETSIG", "239.1.2.3", "00:1A:79", "portal", "/live/", "8080")

    @Test
    fun aLinkBecomesItsSchemeAndACode() {
        assertEquals(listOf("http", "https", "udp", "stalker"), links.map { Redact.scheme(it) })
        val tags = links.map { Redact.serverTag(it, secret)!! }
        tags.forEach { assertTrue(it, Regex("^[0-9a-f]{6}$").matches(it)) }
        // The same server gives the same code with or without a login; another box's secret gives another.
        assertEquals(Redact.serverTag("http://line.example-iptv.test:8080/a", secret), tags[0])
        assertFalse(Redact.serverTag(links[0], "another box") == tags[0])
        assertNull(Redact.serverTag("/data/user/0/app/files/rec.ts", secret))
    }

    @Test
    fun errorTextLosesLinksServersAndLogins() {
        val text = Redact.text(
            "Unable to connect to ${links[0]} (line.example-iptv.test:8080) from 10.0.0.12, username=jdoe password: hunter2 token=abc123SECRET",
        )!!
        forbidden.forEach { assertFalse("$it in $text", text.contains(it)) }
        assertTrue(text, text.startsWith("Unable to connect to (link)"))
        assertTrue(Redact.text("x".repeat(500))!!.length <= 120)
        assertNull(Redact.text("  "))
    }

    @Test
    fun theStoredLineAndTheSharedLogHoldNoneOfIt() {
        val records = links.mapIndexed { i, url ->
            val s = PlaybackSession(PlaybackRecord(atMs = 1_000L + i, kind = PlaybackRecord.Kind.LIVE, channel = "News One", number = 7, playlistId = 3, channelKey = "xt:1234",
                scheme = Redact.scheme(url), linkTag = Redact.serverTag(url, secret)), 0)
            s.gaveUp("Can't reach $url: HTTP 403 for user jdoe password=hunter2")
            s.reconnect("no data or connection lost")
            s.finish(50_000, PlaybackRecord.Ended.ERROR, null)
        }
        val lines = records.map { RecordCodec.encode(it) }
        val export = RecordExport.text(records, 60_000, java.util.TimeZone.getTimeZone("UTC"))
        for (blob in lines + export) forbidden.filter { it != "1234" }.forEach { assertFalse("$it in $blob", blob.contains(it)) }
        assertFalse("the export leaves out the playlist and channel keys", export.contains("xt:1234"))
        assertTrue(export.contains("News One"))
        assertTrue(export, export.contains("PROBLEM="))
        records.zip(lines).forEach { (r, line) -> assertEquals(r, RecordCodec.decode(line)) }
    }
}
