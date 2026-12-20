package app.tiviate.ui.player

import app.tiviate.data.Category

/**
 * Sedate box-fixes (P4): Channel Up and Down in a list that reorders itself as channels play (Recent: each channel
 * played goes to its top). Stepping through the list as it is now jumped about (CH- from 1629 landed on 5, far down the
 * list): each press now follows the list as it was when surfing started. A new surf starts when the group changes or
 * the channel on screen is not the one the last press landed on (the viewer picked one some other way).
 */
internal class SurfOrder {
    private var category: Category? = null
    private var ids: List<Long> = emptyList()
    private var landed: Long? = null

    /** The ids to step through from [fromId]: [load] gives the list as it is now. Other lists are read fresh each time. */
    suspend fun ids(category: Category, fromId: Long, load: suspend () -> List<Long>): List<Long> {
        if (!reorders(category)) return load()
        if (category != this.category || fromId != landed || fromId !in ids) {
            this.category = category
            ids = load()
        }
        return ids
    }

    /** The press landed on [id]: the next press goes on from there in the same order. */
    fun landedOn(id: Long) { landed = id }

    companion object {
        fun reorders(category: Category) = category == Category.Recent || category == Category.AllRecent

        /** The id after (or before) [currentId] in [ids], round the end; the first when it isn't there. */
        fun step(ids: List<Long>, currentId: Long, forward: Boolean): Long? {
            if (ids.isEmpty()) return null
            val i = ids.indexOf(currentId)
            if (i < 0) return ids.first()
            return ids[Math.floorMod(i + if (forward) 1 else -1, ids.size)]
        }
    }
}
