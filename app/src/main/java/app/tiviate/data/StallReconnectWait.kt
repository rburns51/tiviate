package app.tiviate.data

/**
 * Sedate TV (reddit-fixes, report A): "Reconnect a stalled channel after" (Settings > Playback), kept on each box.
 *
 * [AUTOMATIC] keeps the rules live TV had before this setting (a channel that played reconnects when no bytes arrived for
 * 20 s, or after 45 s of loading in all, after first carrying on in place). A number of seconds reconnects a live channel
 * whose picture has not moved for that long, whether or not bytes still trickle in ([app.tiviate.player.StallReconnect]).
 * [OFF] never reconnects a stalled channel by itself: the viewer uses Reload. Errors from the provider (a dropped
 * connection, a stream that ended) still retry as before, with every choice.
 */
enum class StallReconnectWait(override val english: String, val seconds: Int?) : Labelled {
    AUTOMATIC("Automatic", null),
    S5("5 seconds", 5),
    S10("10 seconds", 10),
    S15("15 seconds", 15),
    S20("20 seconds", 20),
    S30("30 seconds", 30),
    OFF("Off", null),
    ;

    /** The wait in milliseconds for a chosen number; null for [AUTOMATIC] and [OFF]. */
    val waitMs: Long? get() = seconds?.let { it * 1_000L }

    companion object {
        /** A stored name, or [AUTOMATIC] for none or one this version does not know. */
        fun fromStored(name: String?): StallReconnectWait = entries.firstOrNull { it.name == name } ?: AUTOMATIC
    }
}
