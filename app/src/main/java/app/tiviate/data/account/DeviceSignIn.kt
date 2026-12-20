package app.tiviate.data.account

import kotlinx.coroutines.delay

/**
 * The TV's side of the device sign-in: start, poll at the pace the server sets, start again with a fresh code when the
 * old one expired. It ends when the phone approved or refused, or when the server can't be reached.
 */
class DeviceSignIn(
    private val client: AccountClient,
    private val deviceName: String,
    private val appVersion: String,
    /** Tests pass a clock-free wait. */
    private val wait: suspend (Long) -> Unit = { delay(it) },
    /** How many answers in a row may fail before the TV says it can't reach the server. */
    private val failuresAllowed: Int = 4,
) {
    sealed interface Outcome {
        data class Approved(val approved: PollResult.Approved) : Outcome
        data object Denied : Outcome
        data object Unreachable : Outcome
    }

    /**
     * Runs until there is an [Outcome]. [onCode] gets each code to show (the first one, and each fresh one after an
     * expiry). [first] is a code already started by the caller (the phone page that typed the server address).
     */
    suspend fun run(base: String, first: DeviceStart? = null, onCode: (DeviceStart) -> Unit): Outcome {
        var start = first
        while (true) {
            val current = start ?: client.start(base, deviceName, appVersion) ?: return Outcome.Unreachable
            start = null
            onCode(current)
            var interval = current.intervalSec
            var failures = 0
            while (true) {
                wait(interval * 1000L)
                when (val r = client.poll(base, current.deviceCode)) {
                    PollResult.Pending -> failures = 0
                    is PollResult.SlowDown -> { interval = maxOf(interval, r.intervalSec); failures = 0 }
                    is PollResult.Approved -> return Outcome.Approved(r)
                    PollResult.Denied -> return Outcome.Denied
                    PollResult.Expired -> break
                    PollResult.Failed -> if (++failures > failuresAllowed) return Outcome.Unreachable
                }
            }
        }
    }
}
