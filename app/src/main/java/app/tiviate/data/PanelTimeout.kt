package app.tiviate.data

/**
 * "Close the channel list and options after" (Sedate TV, round 8). Sedate TV offers 15, 20 and 30 seconds and Never,
 * and starts at 15 s: a shorter value kept from before (or set from the account page) is read as 15 s, so the channel
 * list and the player bar close after exactly the time the row shows. Other builds keep 10, 20, 30 and Never.
 */
object PanelTimeout {
    /** The least Sedate TV waits (0 is Never and stays). */
    const val SEDATE_MIN_SEC = 15

    fun default(sedate: Boolean): Int = if (sedate) SEDATE_MIN_SEC else 10

    /** The row's choices in the order OK steps through them; 0 is Never. */
    fun choices(sedate: Boolean): List<Int> = if (sedate) listOf(15, 20, 30, 0) else listOf(0, 10, 20, 30)

    /** [stored] as the app uses and shows it. */
    fun shown(stored: Int, sedate: Boolean): Int = if (sedate && stored in 1 until SEDATE_MIN_SEC) SEDATE_MIN_SEC else stored

    /** The choice after [stored]. */
    fun next(stored: Int, sedate: Boolean): Int = choices(sedate).let { list -> list[(list.indexOf(shown(stored, sedate)) + 1).mod(list.size)] }
}
