package app.tiviate.data.record

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * Sedate TV: a recording whose stream goes away (the box's network drops, the provider stops answering) waits for it
 * and carries on in the same file until the programme's end, so the viewer finds one recording with a gap rather than
 * a recording that ended early. A recording whose app was closed or whose box restarted carries on the same way when
 * WorkManager runs it again ([RecordingWorker], "resuming"). How the stream itself is read is [StreamRecorder]'s.
 */
internal object RecordingResume {
    /** Between tries while the stream is away: the recorder itself already retried for about half a minute. */
    const val WAIT_MS = 10_000L

    /** Too close to the end to be worth another connection. */
    const val END_MARGIN_MS = 5_000L

    /**
     * A failure that may pass: the network (no address, refused, timed out, reset), the recorder giving up on a stream
     * that "kept stopping", or a server's passing answer (5xx, 408, 429). A refusal (401, 403, 404), a protected or
     * encrypted stream, sound sent separately or a full disk ends the recording as before.
     */
    fun passing(e: Throwable): Boolean {
        if (e is HttpStatusException) return e.passing
        if (e.message == KEPT_STOPPING) return true
        var c: Throwable? = e
        while (c != null) {
            if (c is java.net.UnknownHostException || c is java.net.ConnectException || c is java.net.SocketTimeoutException ||
                c is java.net.NoRouteToHostException || c is java.net.SocketException || c is javax.net.ssl.SSLException ||
                c is java.io.EOFException || c is java.io.InterruptedIOException
            ) return true
            c = c.cause
        }
        return false
    }

    /**
     * Runs [pass] (one recording pass, which throws when the stream is lost) until it ends by itself, carrying on after
     * each passing failure until [untilMs]: [onDrop] first (the file is readied to be added to), then it waits while
     * [online] says the network is away. Past the end, or for a failure that won't pass, the failure is thrown as before.
     */
    suspend fun <T> untilTheEnd(
        untilMs: Long,
        clock: () -> Long = System::currentTimeMillis,
        /** The end as it stands now: later than [untilMs] once the viewer has made the recording longer. */
        later: (Long) -> Long = { it },
        online: suspend () -> Boolean,
        pause: suspend (Long) -> Unit,
        onDrop: suspend (IOException) -> Unit,
        pass: suspend () -> T,
    ): T {
        while (true) {
            try {
                return pass()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!passing(e) || clock() >= later(untilMs) - END_MARGIN_MS) throw e
                onDrop(e)
                do { pause(WAIT_MS) } while (clock() < later(untilMs) && !online())
                if (clock() >= later(untilMs) - END_MARGIN_MS) throw e
            }
        }
    }

    /**
     * True when the device has a network at all. Not "reaches the internet": a provider on the home network (a local
     * server) must be tried again as soon as the Wi-Fi or cable is back.
     */
    fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        cm.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ?: false
    }.getOrDefault(true)

    /** [StreamRecorder]'s message when a plain stream kept dropping. */
    private const val KEPT_STOPPING = "The stream kept stopping"
}
