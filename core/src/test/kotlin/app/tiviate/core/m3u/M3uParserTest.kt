package app.tiviate.core.m3u

import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class M3uParserTest {

    private fun parse(text: String): Triple<List<M3uHeader>, List<M3uEntry>, M3uStats> {
        val headers = mutableListOf<M3uHeader>()
        val entries = mutableListOf<M3uEntry>()
        val stats = M3uParser.parse(Buffer().writeUtf8(text), onHeader = { headers += it }, onEntry = { entries += it })
        return Triple(headers, entries, stats)
    }

    /** GitHub issue #7: archives the playlist states on its first line, or as days only (tvg-rec, timeshift). */
    @Test
    fun archivesStatedForTheWholePlaylistOrAsDaysOnly() {
        val (_, entries, _) = parse(
            """#EXTM3U catchup="shift" catchup-days="5"
            |#EXTINF:-1,Uses the playlist's archive
            |http://h/1.m3u8
            |#EXTINF:-1 catchup="flussonic" catchup-days="2",Has its own
            |http://h/2/index.m3u8
            |#EXTINF:-1 tvg-rec="0",No archive here
            |http://h/3.m3u8
            |""".trimMargin(),
        )
        assertEquals(listOf("shift", "flussonic", null), entries.map { it.catchup })
        assertEquals(listOf(5, 2, 0), entries.map { it.catchupDays })

        val (_, days, _) = parse("#EXTM3U\n#EXTINF:-1 tvg-rec=\"3\",A\nhttp://h/a\n#EXTINF:-1 timeshift=\"4\",B\nhttp://h/b\n#EXTINF:-1,C\nhttp://h/c\n")
        assertEquals("days only: the link decides the type", listOf("auto", "auto", null), days.map { it.catchup })
        assertEquals(listOf(3, 4, null), days.map { it.catchupDays })

        val (_, sourced, _) = parse("#EXTM3U catchup-source=\"?utc={utc}\"\n#EXTINF:-1,D\nhttp://h/d\n")
        assertEquals("the playlist's archive link", "?utc={utc}", sourced.single().catchupSource)
    }

    /** Request headers as TiviMate reads them: #EXTHTTP JSON (before or after #EXTINF) and Kodi's link|Name=value&…. */
    @Test
    fun requestHeadersFromExthttpAndAfterThePipe() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:-1,One
            #EXTHTTP:{"cookie":"s=a\"b; t=1","User-Agent":"Box/1"}
            http://h/one.mpd
            #EXTHTTP:{"Origin":"http://o"}
            #EXTINF:-1,Two
            http://h/two.m3u8?x=1|Cookie=k%3Dv+w&Referer=http%3A%2F%2Fr%2F&User-Agent=Agent%202
            #EXTINF:-1,Three
            http://h/three.ts
            """.trimIndent(),
        )
        val (one, two, three) = entries
        assertEquals("http://h/one.mpd", one.url)
        assertEquals(mapOf("cookie" to "s=a\"b; t=1"), one.headers)
        assertEquals("Box/1", one.userAgent)
        assertEquals("http://h/two.m3u8?x=1", two.url)
        assertEquals(mapOf("Origin" to "http://o", "Cookie" to "k=v+w"), two.headers)
        assertEquals("http://r/", two.referrer)
        assertEquals("Agent 2", two.userAgent)
        assertEquals(emptyMap<String, String>(), three.headers)
        assertEquals(mapOf("Origin" to "http://o", "Cookie" to "k=v+w"), StoredHeaders.decode(StoredHeaders.encode(two.headers)))
    }

    @Test
    fun kodiStreamHeaders() {
        val (_, entries, _) = parse(
            "#EXTM3U\n#EXTINF:-1,K\n#KODIPROP:inputstream.adaptive.stream_headers=cookie=a%3Db&user-agent=K%201\nhttp://h/k.mpd\n",
        )
        assertEquals(mapOf("cookie" to "a=b"), entries.single().headers)
        assertEquals("K 1", entries.single().userAgent)
    }

    @Test
    fun parsesBasicAttributes() {
        val (_, entries, stats) = parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="cnn.us" tvg-name="CNN" tvg-logo="http://logo/cnn.png" group-title="News" tvg-chno="7",CNN
            http://host/live/1.ts
            """.trimIndent(),
        )
        val e = entries.single()
        assertEquals("CNN", e.name)
        assertEquals("http://host/live/1.ts", e.url)
        assertEquals("cnn.us", e.tvgId)
        assertEquals("CNN", e.tvgName)
        assertEquals("http://logo/cnn.png", e.tvgLogo)
        assertEquals("News", e.groupTitle)
        assertEquals(7, e.tvgChno)
        assertEquals(M3uStats(entries = 1, skipped = 0), stats)
    }

    @Test
    fun titleKeepsCommasAfterFirstUnquotedComma() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-name="A, B" group-title="News",CNN, International
            http://h/1
            """.trimIndent(),
        )
        assertEquals("CNN, International", entries.single().name)
        assertEquals("A, B", entries.single().tvgName)
        assertEquals("News", entries.single().groupTitle)
    }

    @Test
    fun singleQuotedAndUnquotedAttributes() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:0 tvg-id='bbc1' group-title=UK tvg-logo="",BBC One
            http://h/2
            """.trimIndent(),
        )
        val e = entries.single()
        assertEquals("bbc1", e.tvgId)
        assertEquals("UK", e.groupTitle)
        assertNull("blank attribute values are treated as absent", e.tvgLogo)
        assertEquals("BBC One", e.name)
    }

    @Test
    fun handlesBomCrlfAndMissingHeader() {
        val text = "﻿#EXTINF:-1 group-title=\"G\",Chan A\r\nhttp://h/a\r\n\r\n#EXTINF:-1,Chan B\r\nhttp://h/b\r\n"
        val (headers, entries, _) = parse(text)
        assertEquals(listOf("Chan A", "Chan B"), entries.map { it.name })
        assertEquals(listOf("http://h/a", "http://h/b"), entries.map { it.url })
        assertEquals(emptyList<M3uHeader>(), headers)
    }

    @Test
    fun headerEpgUrls() {
        val (headers, _, _) = parse(
            """
            #EXTM3U url-tvg="http://a/epg.xml.gz,http://b/epg.xml" x-tvg-url="http://c/x.xml"
            #EXTINF:-1,X
            http://h/x
            """.trimIndent(),
        )
        assertEquals(listOf("http://a/epg.xml.gz", "http://b/epg.xml", "http://c/x.xml"), headers.single().epgUrls)
    }

    @Test
    fun extgrpAppliesWhenNoGroupTitle() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:-1,One
            #EXTGRP:Sports
            http://h/1
            #EXTINF:-1 group-title="Movies",Two
            #EXTGRP:Ignored
            http://h/2
            """.trimIndent(),
        )
        assertEquals(listOf("Sports", "Movies"), entries.map { it.groupTitle })
    }

    @Test
    fun extvlcoptUserAgentAndReferrer() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:-1,Secure
            #EXTVLCOPT:http-user-agent=MyAgent/1.0
            #EXTVLCOPT:http-referrer=https://ref.example/
            https://h/s.m3u8
            """.trimIndent(),
        )
        assertEquals("MyAgent/1.0", entries.single().userAgent)
        assertEquals("https://ref.example/", entries.single().referrer)
    }

    @Test
    fun catchupAttributesStored() {
        val (_, entries, _) = parse(
            """
            #EXTM3U
            #EXTINF:-1 catchup="default" catchup-source="http://h/{utc}" catchup-days="3",Arch
            http://h/a
            """.trimIndent(),
        )
        val e = entries.single()
        assertEquals("default", e.catchup)
        assertEquals("http://h/{utc}", e.catchupSource)
        assertEquals(3, e.catchupDays)
    }

    @Test
    fun skipsEntryWithoutUrlAndCounts() {
        val (_, entries, stats) = parse(
            """
            #EXTM3U
            #EXTINF:-1,Broken
            #EXTINF:-1,Good
            http://h/good
            """.trimIndent(),
        )
        assertEquals(listOf("Good"), entries.map { it.name })
        assertEquals(1, stats.skipped)
        assertEquals(1, stats.entries)
    }

    @Test
    fun urlLineWithoutExtinfUsesUrlAsName() {
        val (_, entries, _) = parse("#EXTM3U\nhttp://h/plain/stream.ts\n")
        assertEquals("http://h/plain/stream.ts", entries.single().url)
        assertEquals("stream.ts", entries.single().name)
    }

    /** An "account expired" page with the renew link alone on a line is not a one-channel playlist. */
    @Test
    fun aPageThatOpensWithTextHasNoChannelsEvenWithALinkOnALine() {
        val (_, entries, stats) = parse("Your subscription has expired.\nRenew it here:\nhttps://provider.example/renew\n")
        assertEquals(0, entries.size)
        assertEquals(3, stats.skipped)
        assertEquals(0, parse("<!DOCTYPE html>\n<p>Log in</p>\nhttps://provider.example/login\n").second.size)
    }

    @Test
    fun aListOfLinksAndAPlaylistBelowAWarningStillLoad() {
        assertEquals(2, parse("http://h/1.ts\nhttp://h/2.ts\n").second.size)
        assertEquals(2, parse("\uFEFFhttp://h/1.ts\nnot a link\nhttp://h/2.ts\n").second.size)
        val (_, entries, _) = parse("Warning: something in /var/www/panel.php on line 12\n#EXTM3U\n#EXTINF:-1 group-title=\"New\",One\nhttp://h/1.ts\n")
        assertEquals(listOf("New"), entries.map { it.groupTitle })
    }

    @Test
    fun trailingEntryWithoutUrlIsSkipped() {
        val (_, entries, stats) = parse("#EXTM3U\n#EXTINF:-1,A\nhttp://h/a\n#EXTINF:-1,Dangling\n")
        assertEquals(1, entries.size)
        assertEquals(1, stats.skipped)
    }
}
