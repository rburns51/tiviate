package app.tiviate.data.record

import app.tiviate.data.db.RecordingEntity
import app.tiviate.data.db.RecordingStatus
import app.tiviate.data.record.AutoDelete.Reason
import app.tiviate.data.record.AutoDelete.Rules
import app.tiviate.data.record.AutoDelete.Series
import app.tiviate.data.record.AutoDelete.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Automatic deletion: which finished recordings go, and why, for the rules, the free space and the clock given. */
class AutoDeleteTest {
    private val day = 86_400_000L
    private val gb = 1_000_000_000L
    private val now = 100 * day
    private val dir = "/storage/rec"

    private fun rec(
        id: Long, title: String, start: Long, bytes: Long = gb, status: String = RecordingStatus.DONE,
        key: String = "news", path: String? = "$dir/$id.ts", url: String? = null,
    ) = RecordingEntity(id = id, playlistId = 1, stableKey = key, channelName = "Ch", title = title, startMs = start, stopMs = start + 3_600_000, status = status, path = path, bytes = bytes, url = url)

    private val news = Series(1, "news", "News")

    private fun plan(
        recordings: List<RecordingEntity>, rules: Rules, series: List<Series> = listOf(news), kept: Set<Long> = emptySet(),
        inUse: Set<Long> = emptySet(), storage: Storage? = Storage(dir, 100 * gb), at: Long = now,
    ) = AutoDelete.plan(recordings, rules, series, kept, inUse, storage, at)

    @Test
    fun everyRuleOffDeletesNothing() {
        val all = (1L..20).map { rec(it, "News · E$it", it * day) }
        assertTrue(plan(all, Rules(), storage = Storage(dir, 0)).isEmpty())
        assertFalse(Rules().anyOn)
    }

    @Test
    fun keepLastKeepsTheNewestEpisodesOfEachSeries() {
        val eps = (1L..6).map { rec(it, "News · E$it", it * day) } + rec(7, "Film night", 7 * day)
        val out = plan(eps, Rules(keepLast = 2))
        assertEquals(listOf(4L, 3L, 2L, 1L), out.map { it.recording.id })
        assertTrue(out.all { it.reason == Reason.KeepLast(2, "News") })
    }

    @Test
    fun aSeriesOwnNumberWinsOverTheDefaultAndZeroMeansKeepAll() {
        val sport = Series(1, "sport", "Match")
        val eps = (1L..4).map { rec(it, "News · E$it", it * day) } + (5L..8).map { rec(it, "Match", it * day, key = "sport") }
        val rules = Rules(keepLast = 1, perSeries = mapOf(news.key to 3, sport.key to 0))
        assertEquals("News keeps 3, Match keeps all", listOf(1L), plan(eps, rules, listOf(news, sport)).map { it.recording.id })
        val onlyPerSeries = Rules(perSeries = mapOf(sport.key to 2))
        assertEquals(listOf(6L, 5L), plan(eps, onlyPerSeries, listOf(news, sport)).map { it.recording.id })
        assertTrue(onlyPerSeries.anyOn)
    }

    @Test
    fun aSeriesMatchesItsOwnChannelAndTitleOnly() {
        val eps = listOf(
            rec(1, "News · E1", day), rec(2, "News", 2 * day), rec(3, "news · E3", 3 * day),
            rec(4, "News at Ten", 4 * day), rec(5, "News · E5", 5 * day, key = "other"), rec(6, "News · E6", 6 * day),
        )
        assertEquals("1, 2, 3 and 6 are the series; 6 is newest", listOf(3L, 2L, 1L), plan(eps, Rules(keepLast = 1)).map { it.recording.id })
    }

    @Test
    fun olderThanDeletesFinishedRecordingsPastTheDays() {
        val all = listOf(rec(1, "A", now - 40 * day), rec(2, "B", now - 29 * day), rec(3, "C", now - 31 * day))
        val out = plan(all, Rules(olderThanDays = 30))
        assertEquals(listOf(1L, 3L), out.map { it.recording.id })
        assertTrue(out.all { it.reason == Reason.OlderThan(30) })
    }

    @Test
    fun theClockDecides() {
        val r = rec(1, "A", 0)
        assertTrue(plan(listOf(r), Rules(olderThanDays = 7), at = 7 * day).isEmpty())
        assertEquals(1, plan(listOf(r), Rules(olderThanDays = 7), at = 8 * day).size)
    }

    @Test
    fun lowSpaceDeletesTheOldestUntilThereIsRoom() {
        val all = listOf(rec(1, "A", 3 * day, 2 * gb), rec(2, "B", day, gb), rec(3, "C", 2 * day, gb), rec(4, "D", 4 * day, gb))
        val out = plan(all, Rules(minFreeBytes = 5 * gb), storage = Storage(dir, 3 * gb))
        assertEquals("oldest first: B then C free 2 GB", listOf(2L, 3L), out.map { it.recording.id })
        assertTrue(out.all { it.reason == Reason.LowSpace(5 * gb) })
        assertTrue("enough room: nothing goes", plan(all, Rules(minFreeBytes = 5 * gb), storage = Storage(dir, 5 * gb)).isEmpty())
    }

    @Test
    fun lowSpaceCountsWhatTheOtherRulesAlreadyFreed() {
        val all = listOf(rec(1, "A", now - 40 * day, 3 * gb), rec(2, "B", now - 2 * day, gb))
        val out = plan(all, Rules(olderThanDays = 30, minFreeBytes = 4 * gb), storage = Storage(dir, 2 * gb))
        assertEquals(listOf(1L), out.map { it.recording.id })
        assertEquals(Reason.OlderThan(30), out.single().reason)
    }

    @Test
    fun lowSpaceOnlyTouchesRecordingsOnThatStorage() {
        val all = listOf(rec(1, "A", day, path = "/mnt/usb/1.ts"), rec(2, "B", 2 * day), rec(3, "C", 3 * day, path = "${dir}x/3.ts"))
        assertEquals(listOf(2L), plan(all, Rules(minFreeBytes = 10 * gb), storage = Storage(dir, 0)).map { it.recording.id })
        assertTrue("no storage known: the rule waits", plan(all, Rules(minFreeBytes = 10 * gb), storage = null).isEmpty())
    }

    @Test
    fun keptPlayingAndUnfinishedRecordingsAreNeverDeleted() {
        val all = listOf(
            rec(1, "News · E1", now - 90 * day), // kept
            rec(2, "News · E2", now - 80 * day), // playing
            rec(3, "News · E3", now - 70 * day, status = RecordingStatus.RECORDING),
            rec(4, "News · E4", now - 60 * day, status = RecordingStatus.SCHEDULED),
            rec(5, "News · E5", now - 50 * day, status = RecordingStatus.FAILED),
            rec(6, "Film", now - 50 * day, url = "http://x/film.mp4"), // a download
            rec(7, "News · E7", now - 40 * day, path = null),
            rec(8, "News · E8", now - 30 * day),
            rec(9, "News · E9", now - 20 * day),
        )
        val rules = Rules(keepLast = 1, olderThanDays = 1, minFreeBytes = 1_000 * gb)
        assertEquals(listOf(8L), plan(all, rules, kept = setOf(1), inUse = setOf(2, 9), storage = Storage(dir, 0)).map { it.recording.id }.sorted())
    }

    @Test
    fun keptEpisodesDoNotCountTowardsKeepLast() {
        val eps = (1L..4).map { rec(it, "News · E$it", it * day) }
        assertEquals("4 is kept, so 3 and 2 are the last two", listOf(1L), plan(eps, Rules(keepLast = 2), kept = setOf(4)).map { it.recording.id })
    }

    @Test
    fun aPlayingEpisodeStillCountsButStays() {
        val eps = (1L..3).map { rec(it, "News · E$it", it * day) }
        assertEquals(listOf(1L), plan(eps, Rules(keepLast = 1), inUse = setOf(2)).map { it.recording.id })
    }

    @Test
    fun eachRecordingIsListedOnceWithTheFirstReason() {
        val eps = (1L..3).map { rec(it, "News · E$it", now - (40 - it) * day) }
        val out = plan(eps, Rules(keepLast = 1, olderThanDays = 30, minFreeBytes = 100 * gb), storage = Storage(dir, 0))
        assertEquals(listOf(1L, 2L, 3L), out.map { it.recording.id }.sorted())
        assertEquals(3, out.map { it.recording.id }.toSet().size)
        assertEquals(Reason.KeepLast(1, "News"), out.first { it.recording.id == 1L }.reason)
    }

    @Test
    fun itRunsOnlyOnRulesTheViewerWasShown() {
        val rules = Rules(keepLast = 3, olderThanDays = 30)
        assertFalse("nothing agreed yet", AutoDelete.mayRun(rules, agreed = null))
        assertTrue(AutoDelete.mayRun(rules, rules.fingerprint))
        assertFalse("changed elsewhere (a restored backup, a synced setup)", AutoDelete.mayRun(rules.copy(olderThanDays = 7), rules.fingerprint))
        assertFalse("all off: nothing to run", AutoDelete.mayRun(Rules(), Rules().fingerprint))
    }

    @Test
    fun theFingerprintDoesNotDependOnOrder() {
        val a = Rules(perSeries = linkedMapOf("x" to 1, "y" to 2))
        val b = Rules(perSeries = linkedMapOf("y" to 2, "x" to 1))
        assertEquals(a.fingerprint, b.fingerprint)
    }

    @Test
    fun perSeriesNumbersAreStoredAndReadBack() {
        val stored = AutoDelete.encodePerSeries(mapOf(news.key to 5, Series(2, "a\u001Fb", "Odd").key to 0))
        assertEquals(mapOf(news.key to 5, Series(2, "a\u001Fb", "Odd").key to 0), AutoDelete.decodePerSeries(stored))
        assertEquals(emptyMap<String, Int>(), AutoDelete.decodePerSeries(setOf("junk", "x\u001E")))
    }

    @Test
    fun seriesComeFromTheStoredRules() {
        val stored = setOf(SeriesRecordings.Rule(1, "news", "News", skipRepeats = true).stored, "broken")
        assertEquals(listOf(news), AutoDelete.seriesOf(stored))
    }

    @Test
    fun removalNoticesAreStoredReadBackAndTrimmed() {
        val notes = (1L..30).map { AutoDelete.Notice(it * day, "Show $it", Reason.OlderThan(30)) } +
            AutoDelete.Notice(31 * day, "News · E1", Reason.KeepLast(5, "News")) + AutoDelete.Notice(32 * day, "Big", Reason.LowSpace(2 * gb))
        val text = AutoDelete.encodeNotices(notes, now = 32 * day)
        val back = AutoDelete.decodeNotices(text)
        assertEquals("only the newest 20, newest first", 20, back.size)
        assertEquals(AutoDelete.Notice(32 * day, "Big", Reason.LowSpace(2 * gb)), back[0])
        assertEquals(AutoDelete.Notice(31 * day, "News · E1", Reason.KeepLast(5, "News")), back[1])
        assertEquals("older than 30 days are dropped", listOf<AutoDelete.Notice>(), AutoDelete.decodeNotices(AutoDelete.encodeNotices(notes.take(1), now = 40 * day)))
        assertEquals(emptyList<AutoDelete.Notice>(), AutoDelete.decodeNotices("garbage\nmore"))
    }
}
