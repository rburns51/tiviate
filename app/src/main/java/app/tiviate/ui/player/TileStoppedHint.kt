package app.tiviate.ui.player

/*
 * Sedate TV (ui-fix): how much of the "Not playing" hint a stopped multi-view tile has room for. The smallest pictures
 * (three in the corners of a full one) are 224 x 126 dp, where the full hint ran into the channel's name above it and
 * its second line was cut. Pure, unit-tested in TileStoppedHintTest.
 */
internal enum class StoppedHint {
    /** The refresh icon, "Not playing. Press OK to try again." and "Hold OK for the channel list.". */
    FULL,

    /** The icon and the first sentence. */
    NO_HOLD,

    /** The first sentence alone, in a tighter box. */
    TEXT_ONLY,
}

internal object StoppedHintSize {
    /** The channel's name sits at the top of the tile; the hint stays clear of it above and, centred, below. */
    const val LABEL_DP = 30f
    const val OUTER_DP = 8f
    const val PAD_H_DP = 12f
    const val PAD_V_DP = 8f
    const val ICON_DP = 26f
    const val GAP_DP = 4f
    const val TIGHT_OUTER_DP = 4f
    const val TIGHT_PAD_DP = 6f

    /** The widest a hint line may be in a tile [tileWidthDp] wide. */
    fun textWidth(tileWidthDp: Float): Float = tileWidthDp - 2 * OUTER_DP - 2 * PAD_H_DP

    /** The height the hint may take in a tile [tileHeightDp] tall. */
    fun room(tileHeightDp: Float): Float = tileHeightDp - 2 * LABEL_DP
}

/**
 * The most of the hint that fits [roomDp] of height: [firstDp] is the first sentence's height at the text width (in
 * [firstLines] lines), [holdDp] the second's, which must fit one line ([holdFits]).
 */
internal fun stoppedHint(roomDp: Float, firstDp: Float, firstLines: Int, holdDp: Float, holdFits: Boolean): StoppedHint {
    val s = StoppedHintSize
    val box = 2 * s.OUTER_DP + 2 * s.PAD_V_DP
    val noHold = box + s.ICON_DP + s.GAP_DP + firstDp
    val full = noHold + s.GAP_DP + holdDp
    return when {
        firstLines <= 2 && holdFits && full <= roomDp -> StoppedHint.FULL
        firstLines <= 2 && noHold <= roomDp -> StoppedHint.NO_HOLD
        else -> StoppedHint.TEXT_ONLY
    }
}
