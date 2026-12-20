package app.tiviate.core.match

import app.tiviate.core.match.SportsDetector.fold

/**
 * The two sides of a game as the guide writes them: "Patriots at Chiefs" of "LIVE: NFL\nPatriots at Chiefs",
 * "Liverpool" and "Tottenham Hotspur" of "Premier League: Liverpool v Tottenham Hotspur". [line] is the line they are on.
 * " at " is in plenty of other titles ("News at 5"): a matchup only counts for sport on a sport programme.
 */
data class Matchup(val first: String, val second: String, val line: String) {

    /** Each side's words, folded. */
    val firstWords: List<String> get() = words(first)
    val secondWords: List<String> get() = words(second)

    companion object {
        private val SEPARATOR = Regex("""\s+(?:v|v\.|vs|vs\.|@|at)\s+""", RegexOption.IGNORE_CASE)
        /** What may follow the second side: " - Round 3", " (Replay)", ": Highlights". */
        private val TAIL = Regex("""\s+-\s+|\s*\(|:\s""")

        /** A title on one line: the matchup's line ("Patriots at Chiefs"), else its lines joined with " · ". */
        fun oneLine(title: String, subtitle: String? = null): String = of(title, subtitle)?.line ?: GuideFiller.clean(title).replace("\n", " · ")

        /** The sides from the title's last line with a separator, else the subtitle's; null when there is none. */
        fun of(title: String, subtitle: String?): Matchup? =
            lastIn(GuideFiller.clean(title)) ?: subtitle?.let { lastIn(GuideFiller.clean(it)) }

        /**
         * What the title says about the competition: the first line above the matchup ("LIVE: NCAA Women's Basketball"),
         * or the prefix before the matchup ("Premier League" of "Premier League: Liverpool v Tottenham Hotspur"); null if none.
         */
        fun leagueLine(title: String): String? {
            val lines = GuideFiller.clean(title).lines()
            if (lines.size > 1 && !SEPARATOR.containsMatchIn(lines.first())) return lines.first()
            val line = lines.lastOrNull { SEPARATOR.containsMatchIn(it) } ?: return null
            val before = line.substring(0, SEPARATOR.find(line)!!.range.first)
            return before.substringBeforeLast(": ", "").trim().ifEmpty { null }
        }

        private fun lastIn(text: String): Matchup? = text.lines().asReversed().firstNotNullOfOrNull(::fromLine)

        private fun fromLine(line: String): Matchup? {
            // A prefix ending in ": " goes first, so a separator inside it ("Live at the Apollo: ") is not taken.
            for (body in listOf(line.substringAfterLast(": "), line)) {
                val sep = SEPARATOR.find(body) ?: continue
                val first = body.substring(0, sep.range.first).substringAfterLast(": ").trim()
                val second = body.substring(sep.range.last + 1).split(TAIL, limit = 2).first().trim()
                if (words(first).isNotEmpty() && words(second).isNotEmpty()) return Matchup(first, second, line)
            }
            return null
        }

        internal fun words(side: String): List<String> = fold(side).trim().split(' ').filter { it.isNotEmpty() }
    }
}
