package app.tiviate.data.account

/** What came of an address typed on the TV or sent from the phone. */
sealed interface ConnectResult {
    /** [url] is the normalised address (already saved); [start] is the sign-in that was started on it. */
    data class Ok(val url: String, val start: DeviceStart) : ConnectResult
    /** The address itself is not acceptable ([problem]). */
    data class BadAddress(val problem: ServerAddress.Problem) : ConnectResult
    /** Nothing that answers like a Sedate TV server is there, or it didn't start a sign-in. */
    data object NoServer : ConnectResult
}

/**
 * Checks an address, saves it through [save] when it is a Sedate TV server (GET /v1/info) and starts the device sign-in
 * on it, so the phone can be sent on with [DeviceStart.verificationUriComplete] and the TV polls the same code.
 */
suspend fun connectToServer(
    client: AccountClient, typed: String, deviceName: String, appVersion: String, save: suspend (String) -> Unit,
): ConnectResult {
    val url = when (val p = ServerAddress.parse(typed)) {
        is ServerAddress.Result.Bad -> return ConnectResult.BadAddress(p.problem)
        is ServerAddress.Result.Ok -> p.url
    }
    if (!client.isServer(url)) return ConnectResult.NoServer
    val start = client.start(url, deviceName, appVersion) ?: return ConnectResult.NoServer
    save(url)
    return ConnectResult.Ok(url, start)
}
