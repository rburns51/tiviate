package app.tiviate.player

import java.util.Collections
import java.util.WeakHashMap
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Sedate TV (live-speed, items 3 and 6): one-connection lines. Media3 lets go of an item's connection on its own thread,
 * and a read that is blocked on a stalled connection only ends when the read times out, so the old connection could still
 * be open when the next one is asked for. Every request the player makes passes through this gate; before a new item or a
 * reconnect, the engine takes [snapshot] of the old calls, hands the player the new item, and cancels the old ones at once
 * (a cancelled call closes its socket straight away). The snapshot is taken first so the new item's own calls are never
 * among them.
 */
class CallGate : Interceptor {
    private val calls: MutableSet<Call> = Collections.newSetFromMap(WeakHashMap())

    override fun intercept(chain: Interceptor.Chain): Response {
        val call = chain.call()
        synchronized(calls) { calls += call }
        return chain.proceed(chain.request())
    }

    /** The calls made so far that may still be open. */
    fun snapshot(): List<Call> = synchronized(calls) { calls.toList().also { calls.clear() } }

    companion object {
        /** Closes [calls]; how many were still open. */
        fun close(calls: List<Call>): Int = calls.count { c -> !c.isCanceled().also { c.cancel() } }
    }
}
