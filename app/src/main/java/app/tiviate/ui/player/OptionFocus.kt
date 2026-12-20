package app.tiviate.ui.player

/**
 * Sedate TV (ui-fix): where the player's options bar puts the focus when it opens again. It remembers the last button
 * used, for the session, but only buttons that open a list or a choice: a quick OK must never start or stop something
 * (on the Streamer the bar reopened on Record, 12/19). Anything else opens on Pause.
 */
internal object OptionFocus {
    const val FALLBACK = "option_playpause"

    private val KEPT = setOf(
        "option_channels", "option_audio", "option_speed", "option_subtitles", "option_audio_sync", "option_display",
        "option_zoom", "option_quality", "option_sources", "option_sleep", "option_channel", FALLBACK,
    )

    /** The button to focus for the remembered [tag] (null: none yet). */
    fun restore(tag: String?): String = tag?.takeIf { it in KEPT } ?: FALLBACK
}
