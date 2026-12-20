package app.tiviate.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.tiviate.data.AppSettings
import app.tiviate.data.db.ChannelEntity
import app.tiviate.data.db.PlaylistEntity
import app.tiviate.data.stalker.StalkerLinks
import app.tiviate.data.sync.HttpClients
import app.tiviate.player.DrmSupport
import app.tiviate.player.ManifestTokenInterceptor
import app.tiviate.player.StreamType
import app.tiviate.player.UdpProxy
import java.io.IOException
import okhttp3.OkHttpClient

/**
 * A multi-view tile opens its channel's link as the main player does (Media3Engine.startCurrent), so a channel that plays
 * fullscreen plays in a tile too: a Stalker portal's stored link asks the portal for a fresh one, udp:// and rtp:// go
 * through the UDP proxy from Settings, a manifest's token goes with its segments, and a live stream's made-up length is
 * not believed.
 */
@OptIn(UnstableApi::class)
internal object TileSource {

    /** The same order as the main player: the channel's, the playlist's, a portal's, the one from Settings, the app's. */
    fun userAgent(channel: ChannelEntity, playlist: PlaylistEntity, settings: AppSettings): String =
        channel.userAgent ?: playlist.userAgent ?: StalkerLinks.userAgent(channel.streamUrl) ?: settings.defaultUserAgent ?: HttpClients.defaultUserAgent

    /**
     * [http]'s pool and threads, with a token interceptor of the tile's own: one per stream start, as in the main player,
     * so a manifest's token never reaches another tile's channel.
     */
    fun mediaSources(context: Context, http: OkHttpClient, userAgent: String, channel: ChannelEntity, udpProxy: String?, gate: okhttp3.Interceptor? = null): DefaultMediaSourceFactory {
        // Sedate TV (ui-fix): a stream that goes quiet is dropped after 10 s, not the shared client's 20 s.
        // Sedate box-fixes (P2): [gate] sees the tile's requests, so leaving multi-view can close them at once (TileCalls).
        val client = app.tiviate.player.StreamHttp.of(http).newBuilder().readTimeout(TILE_READ_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
            .apply { gate?.let { addInterceptor(it) } }.addInterceptor(ManifestTokenInterceptor()).build()
        val network = OkHttpDataSource.Factory(client)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(channel.requestHeaders())
        val links = ResolvingDataSource.Factory(DefaultDataSource.Factory(context, network)) { spec -> resolve(spec, udpProxy) }
        // Tiles play live channels only (as the main player's "live" outside films and archives).
        val live = StreamType.lengthIsMadeUp(channel.streamUrl)
        val sources = DefaultMediaSourceFactory(if (live) DataSource.Factory { LengthUnknown(links.createDataSource()) } else links)
        // Sedate TV (ui-fix): Media3 tries a failing live stream again six times by itself before it says so; on the
        // Streamer tile 2 stayed black through that with nothing on screen. For a plain live stream, one quiet try,
        // then the tile's own retries (TileRetry: told on screen, then OK) take over. HLS and DASH keep Media3's own.
        sources.setLoadErrorHandlingPolicy(QuickLiveErrors)
        DrmSupport.of(channel)?.let { spec -> val manager = DrmSupport.sessionManager(spec, network); sources.setDrmSessionManagerProvider { manager } }
        return sources
    }

    const val TILE_READ_TIMEOUT_S = 10L
    const val TILE_LOAD_RETRIES = 1

    private fun resolve(spec: DataSpec, udpProxy: String?): DataSpec {
        val link = spec.uri.toString()
        val proxied = UdpProxy.rewrite(link, udpProxy)
        return when {
            proxied != link -> spec.withUri(Uri.parse(proxied))
            spec.uri.scheme != StalkerLinks.SCHEME -> spec
            else -> spec.withUri(Uri.parse(StalkerLinks.resolve(link) ?: throw IOException("The portal gave no link for this channel")))
                .withAdditionalHeaders(StalkerLinks.headers(link))
        }
    }
}

/** Sedate TV (ui-fix): see [TileSource.mediaSources]. */
@OptIn(UnstableApi::class)
private object QuickLiveErrors : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (dataType == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE) TileSource.TILE_LOAD_RETRIES else super.getMinimumLoadableRetryCount(dataType)
}

/**
 * A live stream opened with its length unknown (report #234), so Media3 does not open a second connection to measure it.
 * The same few lines as the private class in Media3Engine.kt, repeated here to leave that file untouched.
 */
@OptIn(UnstableApi::class)
private class LengthUnknown(private val upstream: DataSource) : DataSource by upstream {
    override fun open(dataSpec: DataSpec): Long {
        upstream.open(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }
}
