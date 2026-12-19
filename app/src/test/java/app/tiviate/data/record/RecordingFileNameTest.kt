package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every recording gets a file of its own, with a name every file system accepts (at most 255 bytes). */
class RecordingFileNameTest {
    private val start = 1_790_000_000_000L
    private fun rec(id: Long, title: String, channel: String = "News") =
        RecordingEntity(id = id, playlistId = 1, stableKey = "k", channelName = channel, title = title, startMs = start, stopMs = start, status = RecordingStatus.SCHEDULED)

    /** The longest extension a recording or a download is saved with. */
    private fun fits(name: String) = "$name.mpeg".toByteArray(Charsets.UTF_8).size <= 255

    @Test
    fun recordingTheSameProgrammeTwiceInAMinuteMakesTwoFiles() {
        assertNotEquals(Recordings.fileName(rec(1, "News at Ten")), Recordings.fileName(rec(2, "News at Ten")))
    }

    @Test
    fun episodesOfASeriesWithALongNameGetAFileEach() {
        val series = "The Extraordinarily Long Adventures of a Very Patient Detective and Her Many Friends ".repeat(3)
        val names = (1..3).map { Recordings.fileName(rec(10L + it, "S01E0$it", channel = series)) }
        assertEquals(3, names.toSet().size)
        assertTrue(names.all(::fits))
        assertTrue("the episode still shows", names.withIndex().all { (i, name) -> name.contains("S01E0${i + 1}") })
    }

    @Test
    fun longTitlesInOtherScriptsStayUnder255Bytes() {
        val thai = "ข่าวภาคค่ำประจำวัน".repeat(10)
        val emoji = "🎬".repeat(150) // a pair of UTF-16 chars each: the cut never splits one
        listOf(thai, "東京ニュース特集".repeat(20), "समाचार".repeat(30), emoji).forEach { title ->
            val name = Recordings.fileName(rec(7, title))
            assertTrue(name, fits(name))
            assertEquals("no half of a pair is left", name, String(name.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        }
    }

    @Test
    fun aShortNameIsKeptWhole() {
        val name = Recordings.fileName(rec(42, "News at Ten: Late/Edition"))
        assertTrue(name, name.startsWith("News - News at Ten_ Late_Edition - "))
        assertTrue(name, name.endsWith("(42)"))
    }
}
