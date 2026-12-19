package app.tiviate.data.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.EpgOrigin
import app.tiviate.data.db.EpgSourceEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EpgSyncerTest {

    private val h = SyncHarness()

    @After
    fun tearDown() = h.close()

    private fun epg(title: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <tv>
          <channel id="news.one"><display-name>News One</display-name><icon src="http://epg/n1.png"/></channel>
          <channel id="9001"><display-name>Sport Two</display-name><icon src="http://epg/s2.png"/></channel>
          <channel id="unused"><display-name>Unused</display-name></channel>
          <programme start="20261023093000 +0000" stop="20261023103000 +0000" channel="news.one"><title>$title A</title><icon src="http://img/p1.jpg"/></programme>
          <programme start="20261023103000 +0000" stop="20261023113000 +0000" channel="news.one"><title>$title B</title></programme>
          <programme start="20261023093000 +0000" stop="20261023110000 +0000" channel="9001"><title>$title S</title></programme>
          <programme start="20261023093000 +0000" stop="20261023110000 +0000" channel="unused"><title>Nope</title></programme>
        </tv>"""

    private suspend fun setUpPlaylist(): Long {
        h.routes["/list.m3u"] = {
            text(
                """#EXTM3U url-tvg="${h.url("/epg.xml.gz")}"
                |#EXTINF:-1 tvg-id="news.one" group-title="News",News One HD
                |http://h/1.m3u8
                |#EXTINF:-1 group-title="Sports",UK: Sport Two FHD
                |http://h/2.m3u8
                |#EXTINF:-1 group-title="Sports",No Guide
                |http://h/3.m3u8
                |""".trimMargin(),
            )
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        return id
    }

    private fun guideOf(vararg programmes: Triple<Long, Long, String>): String {
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        return "<tv>" + listOf("news.one", "9001").joinToString("") { id ->
            "<channel id=\"$id\"><display-name>${if (id == "9001") "Sport Two" else "News One"}</display-name></channel>"
        } + listOf("news.one", "9001").joinToString("") { id ->
            programmes.joinToString("") { (a, b, t) -> "<programme start=\"${fmt(a)}\" stop=\"${fmt(b)}\" channel=\"$id\"><title>$t</title></programme>" }
        } + "</tv>"
    }

    /** GitHub #44: a guide update says how far it is (by the file's size) while it runs, and nothing once it's done. */
    @Test
    fun aGuideUpdateReportsHowFarItIs() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("Show")) }
        val id = setUpPlaylist()
        val syncer = h.epgSyncer()
        val seen = java.util.Collections.synchronizedList(mutableListOf<EpgSyncer.GuideProgress?>()) as MutableList<EpgSyncer.GuideProgress?>
        val watch = launch(kotlinx.coroutines.Dispatchers.Unconfined) { syncer.progress.collect { seen += it } }
        syncer.syncForPlaylist(id)
        watch.cancel()
        assertTrue("a percentage while reading: $seen", seen.any { (it?.percent ?: -1) in 1..100 })
        assertNull("nothing once done", syncer.progress.value)
    }

    /** Free-TV's playlist lists over a hundred guide links: each one is read, and one that fails doesn't stop the rest. */
    @Test
    fun everyGuideLinkInThePlaylistHeaderIsRead() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun programme(channel: String, title: String) = "<programme start=\"${fmt(h.now)}\" stop=\"${fmt(h.now + hour)}\" channel=\"$channel\"><title>$title</title></programme>"
        fun channel(id: String, name: String) = "<channel id=\"$id\"><display-name>$name</display-name></channel>"
        h.routes["/a.xml.gz"] = { gzipOctet("<tv>${channel("news.one", "News One")}${programme("news.one", "From A")}</tv>") }
        h.routes["/b.xml.gz"] = {
            gzipOctet("<tv>${channel("news.one", "News One")}${channel("9001", "Sport Two")}${programme("news.one", "Also in B")}${programme("9001", "From B")}</tv>")
        }
        h.routes["/list.m3u"] = {
            text(
                "#EXTM3U x-tvg-url=\"${h.url("/a.xml.gz")}, ${h.url("/missing.xml.gz")}, ${h.url("/b.xml.gz")}\"\n" +
                    "#EXTINF:-1 tvg-id=\"news.one\",News One HD\nhttp://h/1.m3u8\n#EXTINF:-1,UK: Sport Two FHD\nhttp://h/2.m3u8\n",
            )
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)

        suspend fun titles(name: String): List<String> {
            val ref = h.db.channels().allInPlaylist(id).first { it.name == name }.epgRef ?: return emptyList()
            return h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title }
        }
        assertEquals("once, from the first link that has it", listOf("From A"), titles("News One HD"))
        assertEquals("the third link is read too", listOf("From B"), titles("UK: Sport Two FHD"))
    }

    @Test
    fun aGuideLinkThatFailsKeepsItsChannelsProgrammesUntilItLoadsAgain() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun guide(id: String, name: String, vararg titles: String) = gzipOctet(
            "<tv><channel id=\"$id\"><display-name>$name</display-name></channel>" + titles.withIndex().joinToString("") { (i, t) ->
                "<programme start=\"${fmt(h.now + i * hour)}\" stop=\"${fmt(h.now + (i + 1) * hour)}\" channel=\"$id\"><title>$t</title></programme>"
            } + "</tv>",
        )
        h.routes["/a.xml.gz"] = { guide("news.one", "News One", "From A") }
        h.routes["/b.xml.gz"] = { guide("9001", "Sport Two", "From B", "Later B") }
        h.routes["/list.m3u"] = {
            text(
                "#EXTM3U x-tvg-url=\"${h.url("/a.xml.gz")}, ${h.url("/b.xml.gz")}\"\n" +
                    "#EXTINF:-1 tvg-id=\"news.one\",News One HD\nhttp://h/1.m3u8\n#EXTINF:-1,UK: Sport Two FHD\nhttp://h/2.m3u8\n",
            )
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        suspend fun ref(name: String) = h.db.channels().allInPlaylist(id).first { it.name == name }.epgRef
        suspend fun titles(name: String): List<String> =
            ref(name)?.let { r -> h.db.epg().programmesFor(listOf(r), 0, Long.MAX_VALUE).map { it.title } } ?: emptyList()
        assertEquals(listOf("From B", "Later B"), titles("UK: Sport Two FHD"))

        h.routes["/a.xml.gz"] = { guide("news.one", "News One", "New A") }
        h.routes.remove("/b.xml.gz") // this refresh it answers 404
        h.epgSyncer().syncForPlaylist(id)
        assertEquals(listOf("New A"), titles("News One HD"))
        assertNotNull("the channel keeps its guide link", ref("UK: Sport Two FHD"))
        assertEquals("and its programmes", listOf("From B", "Later B"), titles("UK: Sport Two FHD"))

        h.routes["/b.xml.gz"] = { guide("9001", "Sport Two", "New B") }
        h.epgSyncer().syncForPlaylist(id)
        assertEquals(listOf("New B"), titles("UK: Sport Two FHD"))
    }

    /** GitHub issue #7: some guides list every programme twice (once with a "." added): it is shown once. */
    @Test
    fun aProgrammeListedTwiceIsKeptOnce() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun programme(start: Long, title: String) = "<programme start=\"${fmt(start)}\" stop=\"${fmt(start + hour)}\" channel=\"bcu\"><title>$title</title></programme>"
        h.routes["/epg.xml.gz"] = {
            gzipOctet("<tv><channel id=\"bcu\"><display-name>BCU Comedy HD</display-name></channel>" +
                programme(h.now, "Batya 2 (2025).") + programme(h.now, "Batya 2 (2025)") + programme(h.now + hour, "Minecraft (2025).") + programme(h.now + hour, "Minecraft (2025)") + "</tv>")
        }
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml.gz")}\"\n#EXTINF:-1,BCU Comedy HD\nhttp://h/1.m3u8\n") }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        val ref = h.db.channels().allInPlaylist(id).single().epgRef!!
        assertEquals(listOf("Batya 2 (2025).", "Minecraft (2025)."), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
    }

    /** GitHub issue #29: the second copy starts a few seconds later ("Великолепный." 13:34:00, "Великолепный" 13:34:12); back-to-back episodes stay. */
    @Test
    fun aProgrammeListedTwiceSecondsApartIsKeptOnce() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun programme(start: Long, length: Long, title: String) = "<programme start=\"${fmt(start)}\" stop=\"${fmt(start + length)}\" channel=\"bcu\"><title>$title</title></programme>"
        val t = h.now / 60_000 * 60_000
        h.routes["/epg.xml.gz"] = {
            gzipOctet("<tv><channel id=\"bcu\"><display-name>BCU Stars HD</display-name></channel>" +
                programme(t, 2 * hour, "Великолепный.") + programme(t + 12_000, 2 * hour - 12_000, "Великолепный") +
                programme(t + 2 * hour, 5 * 60_000, "Peppa Pig") + programme(t + 2 * hour + 5 * 60_000, 5 * 60_000, "Peppa Pig") + "</tv>")
        }
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml.gz")}\"\n#EXTINF:-1,BCU Stars HD\nhttp://h/1.m3u8\n") }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        val ref = h.db.channels().allInPlaylist(id).single().epgRef!!
        assertEquals(listOf("Великолепный.", "Peppa Pig", "Peppa Pig"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
    }

    /** GitHub issue #9: a guide of the playlist that names the channel but has no programmes for it doesn't win over one that has them. */
    @Test
    fun aGuideWithProgrammesWinsOverOneThatOnlyNamesTheChannel() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        // The playlist's own guide knows the channel but lists nothing for it; the guide the viewer added has its programmes.
        h.routes["/own.xml.gz"] = { gzipOctet("<tv><channel id=\"stale\"><display-name>Markíza</display-name></channel></tv>") }
        h.routes["/added.xml.gz"] = {
            gzipOctet("<tv><channel id=\"8-markiza\"><display-name>Markíza</display-name></channel><programme start=\"${fmt(h.now)}\" stop=\"${fmt(h.now + hour)}\" channel=\"8-markiza\"><title>Kobra 11</title></programme></tv>")
        }
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/own.xml.gz")}\"\n#EXTINF:-1,Markíza\nhttp://h/1.m3u8\n") }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.db.epg().insertSource(EpgSourceEntity(url = h.url("/added.xml.gz"), name = "Added", origin = EpgOrigin.MANUAL))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)

        val ch = h.db.channels().allInPlaylist(id).single()
        assertTrue("linked to the guide with programmes, was ${ch.epgRef}", ch.epgRef.orEmpty().endsWith(":8-markiza"))
        assertEquals(listOf("Kobra 11"), h.db.epg().programmesFor(listOf(ch.epgRef!!), 0, Long.MAX_VALUE).map { it.title })
    }

    /** GitHub issue #4: guides that start at "now" made every refresh empty the archive. */
    @Test
    fun aRefreshKeepsProgrammesThatAiredAsFarBackAsTheChannelsArchive() = runBlocking {
        val hour = 3_600_000L
        val day = 24 * hour
        h.now = 1_795_000_000_000L
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf(
            Triple(h.now - 4 * day, h.now - 4 * day + hour, "Too old"),
            Triple(h.now - 2 * day, h.now - 2 * day + hour, "Two days ago"),
            Triple(h.now - 2 * day + hour, h.now - 2 * day + 2 * hour, "Then"),
            Triple(h.now - 3 * hour, h.now - 2 * hour, "Earlier today"),
            Triple(h.now - hour, h.now + hour, "Just ended"),
            Triple(h.now + hour, h.now + 3 * hour, "Replaced by the new guide"),
        )) }
        val id = setUpPlaylist()
        // News One has a 3-day archive; Sport Two has none.
        val news = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }
        h.db.channels().updateAllBlocking(listOf(news.copy(catchupType = "flussonic", catchupDays = 3)))
        h.epgSyncer().syncForPlaylist(id)

        // Tomorrow's guide only lists what is on from now.
        h.now += 2 * hour
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf(Triple(h.now - hour, h.now + hour, "On air, corrected"), Triple(h.now + hour, h.now + 2 * hour, "Next"))) }
        h.epgSyncer().syncForPlaylist(id)

        suspend fun titles(name: String): List<String> {
            val ref = h.db.channels().allInPlaylist(id).first { it.name == name }.epgRef!!
            return h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title }
        }
        assertEquals(listOf("Two days ago", "Then", "Earlier today", "Just ended", "On air, corrected", "Next"), titles("News One HD"))
        assertEquals("no archive: one day, as set", listOf("Earlier today", "Just ended", "On air, corrected", "Next"), titles("UK: Sport Two FHD"))
    }

    @Test
    fun gzEpgMatchesByIdAndNameAndLinksLogoFallback() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("First")) }
        val id = setUpPlaylist()
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(3, result.programmes)

        val ch = h.db.channels().allInPlaylist(id).associateBy { it.name }
        val news = ch.getValue("News One HD")
        val sport = ch.getValue("UK: Sport Two FHD")
        assertTrue(news.epgRef!!.endsWith(":news.one"))
        assertTrue(sport.epgRef!!.endsWith(":9001"))
        assertNull(ch.getValue("No Guide").epgRef)
        assertEquals("http://epg/s2.png", sport.logoFallback)

        val progs = h.db.epg().programmesFor(listOf(news.epgRef!!), 0, Long.MAX_VALUE)
        assertEquals(listOf("First A", "First B"), progs.map { it.title })
        assertEquals("http://img/p1.jpg", progs.first().iconUrl)
    }

    @Test
    fun refreshSwapsGenerationWithoutEverShowingEmptyGuide() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("First")) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)
        val ref = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!

        // While the second download is being served, the old guide must still be visible.
        val seenDuringRefresh = mutableListOf<String>()
        val served = CountDownLatch(1)
        h.routes["/epg.xml.gz"] = {
            runBlocking { seenDuringRefresh += h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title } }
            served.countDown()
            gzipOctet(epg("Second"))
        }
        h.now += 60_000
        h.epgSyncer().syncForPlaylist(id)
        assertEquals(listOf("First A", "First B"), seenDuringRefresh)
        assertEquals(listOf("Second A", "Second B"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
        val sourceId = ref.substringBefore(':').toLong()
        assertEquals(3, h.db.epg().countProgrammes(sourceId))
    }

    @Test
    fun brokenEpgKeepsPreviousGuideAndRecordsError() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("First")) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)
        h.routes["/epg.xml.gz"] = { text("not found", code = 404) }
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(1, result.failedSources)
        val ref = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!
        assertEquals(listOf("First A", "First B"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
        val source = h.db.epg().autoSource(id)!!
        assertTrue(source.lastError!!.contains("404"))
    }

    /**
     * An Xtream panel's xmltv.php lists its channels but no programmes while its own guide grab runs (or after it failed).
     * Taking that as the new guide emptied every channel until the next good refresh: the guide already here stays.
     */
    @Test
    fun aGuideWithChannelsButNoProgrammesKeepsTheGuideAlreadyHere() = runBlocking {
        val hour = 3_600_000L
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf(Triple(h.now - hour, h.now + hour, "On now"), Triple(h.now + hour, h.now + 2 * hour, "Next"))) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)

        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf()) }
        h.now += 60_000
        val result = h.epgSyncer().syncForPlaylist(id)

        val ref = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!
        assertEquals(listOf("On now", "Next"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
        assertEquals(1, result.failedSources)
        assertEquals("Settings says why the guide didn't change", EpgSyncer.NO_PROGRAMMES, h.db.epg().autoSource(id)!!.lastError)
    }

    /**
     * Of two guide links, one sends its channels but no programmes this time: like a link that failed, its channels keep
     * their programmes, and the other link's channels get their new ones.
     */
    @Test
    fun oneOfTwoGuideLinksWithChannelsButNoProgrammesKeepsItsChannelsProgrammes() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun guide(id: String, name: String, vararg titles: String) = gzipOctet(
            "<tv><channel id=\"$id\"><display-name>$name</display-name></channel>" + titles.withIndex().joinToString("") { (i, t) ->
                "<programme start=\"${fmt(h.now + i * hour)}\" stop=\"${fmt(h.now + (i + 1) * hour)}\" channel=\"$id\"><title>$t</title></programme>"
            } + "</tv>",
        )
        h.routes["/a.xml.gz"] = { guide("news.one", "News One", "From A") }
        h.routes["/b.xml.gz"] = { guide("9001", "Sport Two", "From B", "Later B") }
        h.routes["/list.m3u"] = {
            text(
                "#EXTM3U x-tvg-url=\"${h.url("/a.xml.gz")}, ${h.url("/b.xml.gz")}\"\n" +
                    "#EXTINF:-1 tvg-id=\"news.one\",News One HD\nhttp://h/1.m3u8\n#EXTINF:-1,UK: Sport Two FHD\nhttp://h/2.m3u8\n",
            )
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        suspend fun titles(name: String): List<String> =
            h.db.channels().allInPlaylist(id).first { it.name == name }.epgRef?.let { r -> h.db.epg().programmesFor(listOf(r), 0, Long.MAX_VALUE).map { it.title } } ?: emptyList()

        h.routes["/a.xml.gz"] = { guide("news.one", "News One", "New A") }
        h.routes["/b.xml.gz"] = { guide("9001", "Sport Two") } // channels only this time
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(0, result.failedSources)
        assertEquals("the other link's channel is replaced", listOf("New A"), titles("News One HD"))
        assertEquals("the empty link's channel keeps its programmes", listOf("From B", "Later B"), titles("UK: Sport Two FHD"))
        assertNull(h.db.epg().autoSource(id)!!.lastError)
    }

    /** A first guide with no programmes yet is taken as it is: its channels are stored and nothing is reported as failed. */
    @Test
    fun aFirstGuideWithNoProgrammesIsTakenAsItIs() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf()) }
        val id = setUpPlaylist()
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(0, result.failedSources)
        val source = h.db.epg().autoSource(id)!!
        assertNull(source.lastError)
        assertEquals(2, h.db.epg().channels(source.id).size)
        assertTrue(h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!.endsWith(":news.one"))
    }

    /** A stored guide that has all aired has nothing left to protect: an empty guide replaces it, as before. */
    @Test
    fun aGuideThatHasAllAiredIsReplacedByAnEmptyOne() = runBlocking {
        val hour = 3_600_000L
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf(Triple(h.now - 2 * hour, h.now - hour, "Earlier"))) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)

        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf()) }
        h.now += 60_000
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(0, result.failedSources)
        assertNull(h.db.epg().autoSource(id)!!.lastError)
    }

    /**
     * Discussion #19: a guide merged from several files spelled a channel's id in its programmes with other capitals
     * than in its <channel> ("fox.news.hd" for "Fox.News.HD"). The channel was linked, yet showed no programmes.
     */
    @Test
    fun programmesFindTheirChannelWhateverItsCapitals() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        fun programme(channel: String, title: String) = "<programme start=\"${fmt(h.now)}\" stop=\"${fmt(h.now + hour)}\" channel=\"$channel\"><title>$title</title></programme>"
        h.routes["/epg.xml"] = {
            text(
                "<tv><channel id=\"Fox.News.HD\"><display-name>Fox News Channel HD</display-name></channel>" +
                    "<channel id=\"Sky.Two\"><display-name>Sky Two</display-name></channel>" +
                    programme("fox.news.hd", "Jesse Watters Primetime") + programme("SKY.TWO", "Late News") + "</tv>",
            )
        }
        h.routes["/list.m3u"] = {
            text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"Fox.News.HD\",FOX News\nhttp://h/1.m3u8\n#EXTINF:-1,Sky Two\nhttp://h/2.m3u8\n")
        }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        suspend fun titles(name: String) = h.db.channels().allInPlaylist(id).first { it.name == name }.epgRef
            ?.let { ref -> h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title } }
        assertEquals("by tvg-id", listOf("Jesse Watters Primetime"), titles("FOX News"))
        assertEquals("by name", listOf("Late News"), titles("Sky Two"))
    }

    /** GitHub #114: the playlist says tvg-id "arte.de@SD" (a feed), the guide "ARTE.de" (iptv-org list + iptv-epg.org guide). */
    @Test
    fun aTvgIdFindsItsGuideWhateverItsCapitals() = runBlocking {
        val hour = 3_600_000L
        fun fmt(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        h.routes["/epg.xml"] = {
            text(
                "<tv><channel id=\"ARTE.de\"><display-name>DE - ARTE</display-name></channel>" +
                    "<programme start=\"${fmt(h.now)}\" stop=\"${fmt(h.now + hour)}\" channel=\"ARTE.de\"><title>Tracks</title></programme></tv>",
            )
        }
        h.routes["/list.m3u"] = { text("#EXTM3U url-tvg=\"${h.url("/epg.xml")}\"\n#EXTINF:-1 tvg-id=\"arte.de@SD\",Kulturkanal\nhttp://h/1.m3u8\n") }
        val id = h.db.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = h.url("/list.m3u")))
        h.playlistSyncer().sync(id)
        h.epgSyncer().syncForPlaylist(id)
        val ref = h.db.channels().allInPlaylist(id).single().epgRef
        assertEquals(listOf("Tracks"), ref?.let { h.db.epg().programmesFor(listOf(it), 0, Long.MAX_VALUE).map { p -> p.title } })
    }

    /** GitHub #51: a TV whose clock said March 2007 "updated" the guide; it would keep no programmes. It waits for the clock. */
    @Test
    fun aGuideUpdateWaitsForTheTvsClock() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("First")) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)
        val updatedAt = h.db.epg().autoSource(id)!!.lastSyncAt
        val asked = h.server.requestCount
        h.now = java.time.Instant.parse("2007-03-19T22:41:00Z").toEpochMilli()
        val result = h.epgSyncer().syncForPlaylist(id)
        assertEquals(1, result.failedSources)
        assertEquals("nothing downloaded", asked, h.server.requestCount)
        val ref = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!
        assertEquals(listOf("First A", "First B"), h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title })
        val source = h.db.epg().autoSource(id)!!
        assertEquals(updatedAt, source.lastSyncAt)
        assertEquals(EpgSyncer.CLOCK_WRONG, source.lastError)
    }

    @Test
    fun playlistResyncKeepsEpgLinks() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("First")) }
        val id = setUpPlaylist()
        h.epgSyncer().syncForPlaylist(id)
        h.now += 1_000
        h.playlistSyncer().sync(id) // channels rows are replaced
        val news = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }
        assertTrue(news.epgRef!!.endsWith(":news.one"))
    }

    private suspend fun playlistWith(name: String, tvgId: String): Long {
        h.routes["/$name.m3u"] = { text("#EXTM3U\n#EXTINF:-1 tvg-id=\"$tvgId\",$name\nhttp://h/$name.m3u8\n") }
        val id = h.db.playlists().insert(PlaylistEntity(name = name, type = PlaylistType.M3U_URL, url = h.url("/$name.m3u")))
        h.playlistSyncer().sync(id)
        return id
    }

    private suspend fun addManualSource(): Long =
        h.db.epg().insertSource(EpgSourceEntity(url = h.url("/manual.xml"), name = "Manual", origin = EpgOrigin.MANUAL))

    private suspend fun titlesFor(playlistId: Long): List<String> {
        val ref = h.db.channels().allInPlaylist(playlistId).single().epgRef ?: return emptyList()
        return h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title }
    }

    /** GitHub #54: with the playlist's own guide turned off, its channels take the guide the viewer added. */
    @Test
    fun aGuideTurnedOffGivesWayToTheOneAdded() = runBlocking {
        h.routes["/epg.xml.gz"] = { gzipOctet(epg("Own")) }
        h.routes["/manual.xml"] = { text(epg("Added")) }
        val id = setUpPlaylist() // its own guide (url-tvg) and the same channel ids as the added one
        addManualSource()
        h.epgSyncer().syncForPlaylist(id)
        suspend fun titles() = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef
            ?.let { ref -> h.db.epg().programmesFor(listOf(ref), 0, Long.MAX_VALUE).map { it.title } }
        assertEquals("the playlist's own guide comes first", listOf("Own A", "Own B"), titles())

        val own = h.db.epg().autoSource(id)!!
        h.repo().setEpgSourceEnabled(own.id, false)
        assertEquals("the added guide at once", listOf("Added A", "Added B"), titles())
        h.repo().setEpgSourceEnabled(own.id, true)
        assertEquals("on again: back to the playlist's", listOf("Own A", "Own B"), titles())
    }

    @Test
    fun sharedManualSourceKeepsProgrammesForEveryPlaylist() = runBlocking {
        h.routes["/manual.xml"] = { text(epg("M")) }
        val a = playlistWith("A", "news.one")
        val b = playlistWith("B", "9001")
        addManualSource()

        h.epgSyncer().syncForPlaylist(a)
        h.epgSyncer().syncForPlaylist(b) // must not drop the programmes only playlist A uses

        assertEquals(listOf("M A", "M B"), titlesFor(a))
        assertEquals(listOf("M S"), titlesFor(b))
    }

    @Test
    fun syncAllDownloadsASharedSourceOnce() = runBlocking {
        var downloads = 0
        h.routes["/manual.xml"] = { downloads++; text(epg("M")) }
        val a = playlistWith("A", "news.one")
        val b = playlistWith("B", "9001")
        addManualSource()

        h.epgSyncer().syncPlaylists(listOf(a, b))

        assertEquals(1, downloads)
        assertEquals(listOf("M A", "M B"), titlesFor(a))
        assertEquals(listOf("M S"), titlesFor(b))
    }

    @Test
    fun pastDaysSettingControlsWhatIsKept() = runBlocking {
        val day = 86_400_000L
        fun xmltvTime(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        val xml = buildString {
            append("""<tv><channel id="news.one"><display-name>News One</display-name></channel>""")
            for ((title, endsAgo) in listOf("Two days ago" to 2 * day, "Four days ago" to 4 * day, "Now" to -day / 24)) {
                val stop = h.now - endsAgo
                append("""<programme start="${xmltvTime(stop - 3_600_000L)}" stop="${xmltvTime(stop)}" channel="news.one"><title>$title</title></programme>""")
            }
            append("</tv>")
        }
        h.routes["/epg.xml.gz"] = { gzipOctet(xml) }
        val id = setUpPlaylist()
        suspend fun ref() = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!

        EpgSyncer(h.db, h.http, newPullParser = { android.util.Xml.newPullParser() }, clock = { h.now }, pastDays = { 3 }).syncForPlaylist(id)
        assertEquals(listOf("Two days ago", "Now"), h.db.epg().programmesFor(listOf(ref()), 0, Long.MAX_VALUE).map { it.title })

        EpgSyncer(h.db, h.http, newPullParser = { android.util.Xml.newPullParser() }, clock = { h.now }, pastDays = { 1 }).syncForPlaylist(id)
        assertEquals(listOf("Now"), h.db.epg().programmesFor(listOf(ref()), 0, Long.MAX_VALUE).map { it.title })
    }

    @Test
    fun withDescriptionsOffOnlyTitlesAreKept() = runBlocking {
        fun xmltvTime(ms: Long) = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(ms))
        h.routes["/epg.xml.gz"] = {
            gzipOctet(
                """<tv><channel id="news.one"><display-name>News One</display-name></channel>""" +
                    """<programme start="${xmltvTime(h.now - 3_600_000L)}" stop="${xmltvTime(h.now + 3_600_000L)}" channel="news.one">""" +
                    """<title>Headlines</title><desc>The day's news.</desc></programme></tv>""",
            )
        }
        val id = setUpPlaylist()
        suspend fun programme() = h.db.epg().programmesFor(listOf(h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!), 0, Long.MAX_VALUE).single()

        EpgSyncer(h.db, h.http, newPullParser = { android.util.Xml.newPullParser() }, clock = { h.now }).syncForPlaylist(id)
        assertEquals("The day's news.", programme().description)

        EpgSyncer(h.db, h.http, newPullParser = { android.util.Xml.newPullParser() }, clock = { h.now }, descriptions = { false }).syncForPlaylist(id)
        assertEquals("Headlines", programme().title)
        assertNull(programme().description)
    }

    /** imd-tv idea (0.7.4): Guide time for one channel moves its programmes, at every update; the others stay. */
    @Test
    fun aChannelsGuideTimeMovesOnlyItsProgrammes() = runBlocking {
        val hour = 3_600_000L
        val id = setUpPlaylist()
        h.routes["/epg.xml.gz"] = { gzipOctet(guideOf(Triple(h.now, h.now + hour, "Show"))) }
        h.epgSyncer().syncForPlaylist(id)
        val news = h.db.channels().allInPlaylist(id).first { it.name == "News One HD" }.epgRef!!
        val sport = h.db.channels().allInPlaylist(id).first { it.name == "UK: Sport Two FHD" }.epgRef!!
        h.epgSyncer(channelOffsets = mapOf(news to 60)).syncForPlaylist(id)
        assertEquals(h.now + hour, h.db.epg().programmesFor(listOf(news), 0, Long.MAX_VALUE).single().startMs)
        assertEquals(h.now, h.db.epg().programmesFor(listOf(sport), 0, Long.MAX_VALUE).single().startMs)
    }
}
