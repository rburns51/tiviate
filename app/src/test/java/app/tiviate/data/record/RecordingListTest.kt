package app.tiviate.data.record

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sedate TV (watch while recording): the growing list beside a recording still being made. */
class RecordingListTest {
    private val root = Files.createTempDirectory("lists").toFile()
    private val stream = (0..2).map { File("src/androidTest/assets/fixture/hls/video/seg0$it.ts").readBytes() }.reduce(ByteArray::plus)
    private val media = "file:/storage/rec/News%20-%20Ten.ts"

    @After
    fun tearDown() { root.deleteRecursively() }

    private fun text(list: RecordingList) = list.file.readText()

    @Test
    fun aPlainRecordingGrowsAsAnEventListOfByteRangesAndEndsWhenItIsDone() {
        val list = RecordingList(RecordingList.dir(root, 7))
        list.start(media)
        assertNull("nothing to play before the first piece", RecordingList.playable(root, 7))
        list.plain(stream, 0, stream.size / 2)
        val growing = text(list)
        assertTrue(growing.startsWith("#EXTM3U\n"))
        assertTrue("an EVENT list: the player can seek back to the start", "#EXT-X-PLAYLIST-TYPE:EVENT\n" in growing)
        assertTrue("still growing", "#EXT-X-ENDLIST" !in growing)
        assertTrue("the tables come first", "#EXT-X-MAP:URI=\"tables_0.ts\"\n#EXTINF:4.000,\n#EXT-X-BYTERANGE:140812@564\n$media\n" in growing)
        assertEquals(376L, File(RecordingList.dir(root, 7), "tables_0.ts").length())
        list.plain(stream, stream.size / 2, stream.size - stream.size / 2)
        list.finish()
        val done = text(list)
        assertTrue(done.endsWith("#EXT-X-ENDLIST\n"))
        assertEquals("three pieces", 3, Regex("#EXT-X-BYTERANGE").findAll(done).count())
        assertEquals("one set of tables: the counters in them don't count as a change", 1, Regex("#EXT-X-MAP").findAll(done).count())
        assertFalse(done.contains("DISCONTINUITY"))
        assertEquals("4", Regex("""#EXT-X-TARGETDURATION:(\d+)""").find(done)!!.groupValues[1])
    }

    @Test
    fun aPieceIsListedOnlyAfterItsBytesAreInTheFile() {
        val list = RecordingList(RecordingList.dir(root, 8))
        // At each flush: how many pieces the list on disk already names.
        val listed = ArrayList<Int>()
        list.flush = { listed += if (list.file.isFile) Regex("#EXT-X-BYTERANGE").findAll(list.file.readText()).count() else 0 }
        list.start(media)
        list.plain(stream, 0, stream.size)
        assertEquals("two whole pieces, each flushed before it is named", listOf(0, 1), listed)
    }

    @Test
    fun anHlsRecordingListsItsSegmentsAndFmp4ItsInit() {
        val list = RecordingList(RecordingList.dir(root, 9))
        list.start("file:/r/x.mp4")
        list.init(0, 600)
        list.segment(600, 1000, 6_000_000)
        list.segment(1600, 900, 5_500_000)
        list.finish()
        val text = text(list)
        assertTrue("#EXT-X-MAP:URI=\"file:/r/x.mp4\",BYTERANGE=\"600@0\"\n#EXTINF:6.000,\n#EXT-X-BYTERANGE:1000@600\nfile:/r/x.mp4\n" in text)
        assertTrue("#EXTINF:5.500,\n#EXT-X-BYTERANGE:900@1600\n" in text)
        assertEquals("6", Regex("""#EXT-X-TARGETDURATION:(\d+)""").find(text)!!.groupValues[1])
    }

    /** The app was closed mid-recording and the recording goes on in the same file: so does its list, after a break. */
    @Test
    fun aRecordingThatGoesOnKeepsItsListAndMarksTheBreak() {
        val dir = RecordingList.dir(root, 10)
        RecordingList(dir).apply { start(media); plain(stream, 0, stream.size); finish() }
        val again = RecordingList(dir)
        again.start(media, startOffset = stream.size.toLong())
        again.plain(stream, 0, stream.size)
        again.finish()
        val text = text(again)
        assertEquals(1, Regex("#EXT-X-ENDLIST").findAll(text).count())
        assertEquals(6, Regex("#EXT-X-BYTERANGE").findAll(text).count())
        assertTrue("the second part points after the first", "#EXT-X-BYTERANGE:140812@${stream.size + 564}\n" in text)
        assertTrue("a break before it, with its tables", "#EXT-X-DISCONTINUITY\n#EXT-X-MAP:URI=\"tables_1.ts\"\n" in text)
    }

    @Test
    fun aRecordingWithNothingPlayableLeavesNoList() {
        val list = RecordingList(RecordingList.dir(root, 11))
        list.start(media)
        list.finish()
        assertNull(RecordingList.playable(root, 11))
    }

    @Test
    fun oldListsOfFinishedRecordingsAreCleanedUp() {
        val now = 10L * 24 * 60 * 60_000
        listOf(1L, 2L, 3L).forEach { id -> RecordingList.dir(root, id).apply { mkdirs(); File(this, "list.m3u8").writeText("x"); setLastModified(now - 2 * 24 * 60 * 60_000) } }
        RecordingList.dir(root, 4).apply { mkdirs(); setLastModified(now - 60_000) }
        RecordingList.cleanUp(root, running = setOf(2L), nowMs = now)
        assertEquals(listOf("2", "4"), root.list()!!.sorted())
    }
}
