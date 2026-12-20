package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/**
 * Guide rows that hold a channel's place and show nothing: "Event Ended", "Next Event in 2 hours", "Signing Off",
 * infomercials, and slot channels whose every row just repeats the channel's name ("NFL REPLAY 5").
 */
object GuideFiller {
    /** The superscript "New" some guides put after a title ("NFLᴺᵉʷ"). */
    private const val NEW_MARK = "ᴺᵉʷ"

    private val STARTS = listOf(
        "event ended", "no event", "no events", "no match", "no matches", "no game", "no games",
        "sign off", "signing off", "off air", "next event", "next match", "next game", "kickoff in", "kick off in",
        "upcoming", "to be announced", "tba", "paid program", "paid programming", "check back", "coming up",
    ).map(::fold)
    private val SHOPPING = listOf("shopping", "consumer").map(::fold).toSet()

    /** The title as shown: without the "New" mark, each line trimmed, empty lines left out. */
    fun clean(title: String): String =
        title.replace(NEW_MARK, "").lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    /** The title's first line ("LIVE: NFL" of "LIVE: NFLᴺᵉʷ\nPatriots at Chiefs"). */
    fun firstLine(title: String): String = clean(title).substringBefore('\n')

    /**
     * True for a placeholder: its first line starts with one ("Event Ended", "Next Match: …"), a category says
     * shopping, or the row only repeats one of the channel's [channelNames] in its title and description.
     * A title that is the channel's name with a real description ("Sky Sports News") is a show.
     */
    fun isFiller(title: String, description: String?, channelNames: Collection<String>, categories: List<String>): Boolean {
        val first = fold(firstLine(title))
        if (STARTS.any { first.startsWith(it) }) return true
        if (SportsDetector.isFillerTitle(title.replace(NEW_MARK, " "))) return true
        if (categories.any { fold(it) in SHOPPING }) return true
        if (description.isNullOrBlank()) return false
        val t = fold(clean(title))
        return fold(clean(description)) == t && channelNames.any { fold(it) == t }
    }
}
