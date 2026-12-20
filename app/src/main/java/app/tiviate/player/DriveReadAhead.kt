package app.tiviate.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * Sedate TV (playback-fix): recordings in Google Drive read through Media3's own disk cache ([CacheDataSource]), at most
 * [MAX_BYTES] (or a tenth of the free space, whichever is less) in the app's cache folder, the least recently used going
 * first. Together with the 2-minute buffer of [BufferProfile.NETWORK_FILE] (which is the read-ahead: Media3 keeps loading
 * that far ahead), a restart after a decoder switch, a reconnect or a seek back reads what came already instead of
 * asking Drive again. Android may also clear the folder when space runs low.
 */
@OptIn(UnstableApi::class)
object DriveReadAhead {
    const val MAX_BYTES = 256L * 1024 * 1024
    @Volatile private var cache: SimpleCache? = null

    private fun cache(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: run {
            val dir = File(context.cacheDir, "drive-readahead")
            dir.mkdirs()
            val bytes = minOf(MAX_BYTES, dir.usableSpace / 10).coerceAtLeast(32L * 1024 * 1024)
            SimpleCache(dir, LeastRecentlyUsedCacheEvictor(bytes), StandaloneDatabaseProvider(context.applicationContext))
        }.also { cache = it }
    }

    fun factory(context: Context, upstream: DataSource.Factory): DataSource.Factory =
        runCatching {
            CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }.getOrDefault(upstream)
}
