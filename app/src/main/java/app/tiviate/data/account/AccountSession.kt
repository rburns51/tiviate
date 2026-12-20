package app.tiviate.data.account

import kotlinx.coroutines.flow.StateFlow

/** Who this TV is signed in as on a Sedate TV account server, if anyone. */
data class AccountInfo(val serverUrl: String, val accountId: String, val email: String, val name: String, val deviceId: String)

/**
 * This TV's sign-in on an account server (contract: the server repo's docs/API.md). The sign-in screens write
 * it and the account sync reads it; neither knows the other.
 */
interface AccountSession {
    /** Null while signed out. */
    val info: StateFlow<AccountInfo?>

    /** The device token for `Authorization: Bearer`, or null while signed out. Never synced, never in a backup. */
    suspend fun token(): String?

    /**
     * The server said this token no longer works (HTTP 401). [wipe] is true when the TV was removed from the
     * account: the caller of this method has already stopped syncing; the implementation forgets the token and,
     * when [wipe], runs the wipe the account sync registered with [onWipe].
     */
    suspend fun rejected(wipe: Boolean)

    /** The account sync registers how to delete what came from the account (provider logins, synced data). */
    fun onWipe(wipe: suspend () -> Unit)
}
