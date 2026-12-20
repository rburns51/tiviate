package app.tiviate.data

/**
 * Sedate TV (live-speed, item 5): "Match TV refresh rate to video" (Settings > Playback), kept on each box. [SEAMLESS] asks
 * the screen through the video's own surface and only for a switch it can make without blanking (Android 11 and later);
 * [ALWAYS] also asks the window for another display mode, which may blank the screen for a moment.
 */
enum class RefreshRateMatch(override val english: String) : Labelled {
    OFF("Off"),
    SEAMLESS("Only when seamless"),
    ALWAYS("Always"),
    ;

    companion object {
        /** A stored name; before this choice existed, the on/off switch meant [ALWAYS] (it switched the display mode). */
        fun fromStored(name: String?, oldSwitch: Boolean?): RefreshRateMatch =
            name?.let { n -> entries.firstOrNull { it.name == n } } ?: if (oldSwitch == true) ALWAYS else OFF
    }
}
