package app.tiviate.ui.guide

/*
 * Sedate TV (ui-fix): the guide's focus is a row number, but what the viewer sees and what OK plays is the channel on that
 * row. When the channel list changes under the focus (another group arriving after the switch, Recent reordering itself
 * after OK, a playlist reload, the guide coming back from full screen), the row number alone pointed at another channel
 * while the details above still described the old one. Measured on a Google TV Streamer (12/19): after a group switch
 * the header kept the previous group's first channel for over 5 s, and after OK in Recent the focus box sat on KCTV
 * while the header said NFL Network, so a second OK would have tuned KCTV. Pure Kotlin, unit-tested in GuideFocusSyncTest.
 */

/** A guide row's channel, tagged with the list it came from ([gen]: one number per playlist and group shown). */
data class GuideRowItem(val gen: Int, val channel: app.tiviate.data.db.ChannelEntity)

/** The key that stays with a channel through a reorder or a reload (row ids can change when a playlist reloads). */
internal fun guideChannelKey(c: app.tiviate.data.db.ChannelEntity): String = "${c.playlistId}:${c.stableKey}"

/** What the guide must do after a check. */
internal sealed interface FocusFix {
    /** Nothing changed under the focus. */
    data object None : FocusFix

    /** The focused row holds another channel now (a new list): pick that channel's programme for the details and OK. */
    data class Repick(val row: Int) : FocusFix

    /** The channel that had the focus moved to [row] in the same list (Recent reordered, a reload): the focus follows it. */
    data class Follow(val row: Int) : FocusFix
}

/**
 * Remembers which channel the focus is on. [check] is called whenever the focus row or the list may have changed; it
 * tells the guide when the row now shows another channel than the one the focus was put on.
 *
 * - A new list ([listGen] changed: another group or playlist): the row stays (the guide put it there), its channel is
 *   new, so the programme is picked again.
 * - The same list, the focus moved: that is the viewer (or the guide) moving; the new channel is remembered.
 * - The same list, the same row, another channel: the list changed under the focus. The focus follows its channel to
 *   its new row; when the channel is gone, the row's new channel is picked instead.
 * - A row not loaded yet (paging): nothing is decided until it is.
 */
internal class FocusAnchor {
    private var gen = Int.MIN_VALUE
    private var row = -1
    private var key: String? = null

    /** The channel the focus is on, as last seen (null: not known yet). */
    val channelKey: String? get() = key

    /** Starts again (the guide opened, or the screen came back): the next check only records. */
    fun forget() {
        gen = Int.MIN_VALUE
        row = -1
        key = null
    }

    /**
     * [listGen]: which list the rows come from; [focusRow]: the focus row now; [keyAt]: the channel key at a row (null:
     * not loaded); [indexOf]: the row of a channel key in the loaded rows (null: not there).
     */
    fun check(listGen: Int, focusRow: Int, keyAt: (Int) -> String?, indexOf: (String) -> Int?): FocusFix {
        val now = keyAt(focusRow)
        if (listGen != gen) {
            val first = gen == Int.MIN_VALUE
            gen = listGen
            row = focusRow
            key = now
            return if (now == null || first) FocusFix.None else FocusFix.Repick(focusRow)
        }
        if (focusRow != row) {
            row = focusRow
            key = now
            return FocusFix.None
        }
        if (now == null || now == key) return FocusFix.None
        val was = key
        if (was != null) {
            val moved = indexOf(was)
            if (moved != null && moved != focusRow) {
                row = moved
                return FocusFix.Follow(moved)
            }
        }
        key = now
        return FocusFix.Repick(focusRow)
    }
}

/**
 * Applies [fix] to [state] the way the guide screen does: the row's programme is picked again from [programmesAt] (the
 * time in view stays). True when the focus changed and the details, the highlight and OK must follow.
 */
internal fun applyFocusFix(fix: FocusFix, state: GuideState, programmesAt: (Int) -> List<app.tiviate.data.db.ProgrammeEntity>): Boolean = when (fix) {
    FocusFix.None -> false
    is FocusFix.Repick -> { state.focusRow(fix.row, programmesAt(fix.row)); true }
    is FocusFix.Follow -> { state.focusRow(fix.row, programmesAt(fix.row)); true }
}

/**
 * When the focused row's programmes arrive (or change), the focus snaps onto the real programme: when it has none yet,
 * or when the programme it holds is not one of this row's (the row showed another channel when it was picked).
 */
internal fun focusNeedsRepick(focused: FocusBlock?, rowProgrammes: List<app.tiviate.data.db.ProgrammeEntity>): Boolean {
    val p = focused?.programme ?: return true
    return rowProgrammes.none { it.id == p.id && it.epgRef == p.epgRef }
}
