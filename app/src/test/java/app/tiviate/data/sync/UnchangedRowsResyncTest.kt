package app.tiviate.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.db.PlaylistType
import app.tiviate.data.db.TiviateDatabase
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A resync writes only the stamp of a channel stored exactly as it would be written again. The rows (every column,
 * ids included) and the search index must end up exactly as when every known row was rewritten in full.
 */
@RunWith(AndroidJUnit4::class)
class UnchangedRowsResyncTest {

    private fun newDb() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TiviateDatabase::class.java)
        .allowMainThreadQueries().build()

    private val fast = newDb()
    private val full = newDb()

    @After
    fun tearDown() {
        fast.close()
        full.close()
    }

    /** The batch write as it was before: every stored row rewritten with a full UPDATE. */
    private fun fullRewrite(db: TiviateDatabase, playlistId: Long, rows: List<ChannelEntity>) = db.runInTransaction {
        val stored = db.channels().storedBlocking(playlistId, rows.map { it.stableKey }).associateBy { it.stableKey }
        val (known, fresh) = rows.partition { it.stableKey in stored }
        db.channels().updateAllBlocking(
            known.map { r ->
                stored.getValue(r.stableKey).let { s ->
                    r.copy(
                        id = s.id, epgRef = s.epgRef, logoFallback = s.logoFallback,
                        name = if (s.renamed) s.name else r.name, renamed = s.renamed,
                        hidden = s.hidden, customSort = s.customSort, addedAt = s.addedAt.takeIf { it > 0 } ?: r.addedAt,
                        epgOverride = s.epgOverride, number = s.ownNumber ?: r.number, ownNumber = s.ownNumber,
                    )
                }
            },
        )
        db.channels().insertNewBlocking(fresh)
    }

    private fun row(pid: Long, i: Int, variant: Int, stamp: Long, position: Int) = ChannelEntity(
        playlistId = pid, stableKey = "k$i", number = position, name = "Channel $i" + if (variant % 4 == 3) " HD" else "",
        originalName = "Channel $i", groupName = "Group ${i % 7}", logoUrl = if (variant % 5 == 4) null else "http://logo/$i.png",
        streamUrl = "http://s/$i?v=${variant % 3}", tvgId = if (i % 4 == 0) null else "c$i.tv", tvgName = null, userAgent = null,
        referrer = null, epgRef = null, logoFallback = null, catchupDays = if (variant % 6 == 5) 3 else null, sortIndex = position,
        syncStamp = stamp, addedAt = stamp,
    )

    @Test
    fun rowsAndSearchEndUpAsWithAFullRewrite() = runBlocking {
        val rnd = Random(181226)
        val pids = listOf(fast, full).map { it.playlists().insert(PlaylistEntity(name = "P", type = PlaylistType.M3U_URL, url = "http://h/l")) }
        assertEquals(pids[0], pids[1])
        val pid = pids[0]
        val variants = IntArray(400)
        var stamp = 1_000L
        repeat(40) { step ->
            stamp += 1_000
            // Most channels stay as they are; some change, some leave, some come back.
            for (i in variants.indices) if (rnd.nextInt(10) == 0) variants[i] = rnd.nextInt(60)
            val listed = variants.indices.filter { rnd.nextInt(12) != 0 }.let { if (step % 9 == 0) it.shuffled(rnd) else it }
            val rows = listed.mapIndexed { p, i -> row(pid, i, variants[i], stamp, p + 1) }
            for (batch in rows.chunked(97)) {
                fast.channels().upsertBlocking(pid, batch)
                fullRewrite(full, pid, batch)
            }
            for (db in listOf(fast, full)) db.channels().deleteStale(pid, keepStamp = stamp)
            // The viewer and the guide change rows between refreshes, the same way in both.
            val pick = (0 until 6).map { rnd.nextInt(variants.size) }
            for (db in listOf(fast, full)) {
                db.channels().setHidden(pid, listOf("k${pick[0]}"), step % 2 == 0)
                db.channels().byKey(pid, "k${pick[1]}")?.let { db.channels().updateAllBlocking(listOf(it.copy(name = "Mine ${pick[1]}", renamed = true))) }
                db.channels().byKey(pid, "k${pick[2]}")?.let { db.channels().setEpgBlocking(it.id, "1:c${pick[2]}.tv", "http://icon/${pick[2]}") }
                db.channels().byKey(pid, "k${pick[3]}")?.let { db.channels().updateAllBlocking(listOf(it.copy(ownNumber = 900 + step, number = 900 + step))) }
                db.channels().byKey(pid, "k${pick[4]}")?.let { db.channels().updateAllBlocking(listOf(it.copy(customSort = step, epgOverride = "1:x"))) }
            }
            assertEquals("step $step rows", full.channels().allInPlaylist(pid).sortedBy { it.id }, fast.channels().allInPlaylist(pid).sortedBy { it.id })
            for (word in listOf("channel*", "hd", "mine*", "channel 1*")) {
                assertEquals("step $step search $word", full.channels().search(pid, word, 1_000).map { it.id }, fast.channels().search(pid, word, 1_000).map { it.id })
            }
        }
    }
}
