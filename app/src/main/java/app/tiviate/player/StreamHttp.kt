package app.tiviate.player

import okhttp3.OkHttpClient
import okhttp3.Protocol

/**
 * Sedate TV (round 6, channels that never started after going full screen): live streams always use HTTP/1.1, one TCP
 * connection per stream.
 *
 * Over HTTPS the app's shared client agrees HTTP/2 with servers that offer it, and then every channel to that host shares
 * ONE connection: the channel on screen, a kept Rewind channel, and the channel being left. Closing a channel over HTTP/2
 * only resets its stream; the bytes the server already sent for it (OkHttp allows up to 16 MB per connection in flight)
 * still have to come down the same connection before anything of the new channel can. On a slow link (a phone hotspot)
 * that queue was tens of seconds: on the Streamer four channel changes in a row showed nothing for 12 to 13 s each while
 * the proxy had sent their first bytes within 1 to 3 s, and the box read no stream data at all for 50 s. A kept channel
 * still downloading on the same connection did the same to the next channel.
 *
 * With HTTP/1.1 each channel has its own connection: closing it drops what was still on the way, and the new channel's
 * first bytes are never queued behind another channel's. The connection pool and threads stay the app's; OkHttp never
 * hands an HTTP/2 connection to a client limited to HTTP/1.1, so the two kinds of connections stay apart.
 */
object StreamHttp {
    val PROTOCOLS: List<Protocol> = listOf(Protocol.HTTP_1_1)

    /** [base]'s pool, timeouts and interceptors, limited to HTTP/1.1. Cheap: one per player or stream start is fine. */
    fun of(base: OkHttpClient): OkHttpClient =
        if (base.protocols == PROTOCOLS) base else base.newBuilder().protocols(PROTOCOLS).build()
}
