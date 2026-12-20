package app.tiviate.data.account

/**
 * What loads this TV's playlists, guide and settings right after a sign-in. The account sync implements it and sets
 * [app.tiviate.AppGraph.accountFirstSync]; the sign-in screens call it and show its progress.
 */
interface AccountFirstSync {
    /**
     * Runs the first sync. [onStep] is called with 0 when "Getting playlist" starts, 1 when "Loading the guide"
     * starts and 2 when "Applying settings and favourites" starts; everything is done when this returns. May throw:
     * the screen then says setup didn't finish and lets the person start watching anyway.
     */
    suspend fun run(onStep: (Int) -> Unit)
}
