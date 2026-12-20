package app.tiviate

import android.content.Context
import org.json.JSONObject

/**
 * Sedate TV (gradle -Psedate): the name the viewer reads, and the few texts of its own. Only Sedate builds use this;
 * in Tiviate and TVphile builds [branded] never calls it and [translations] gives nothing.
 *
 * Every text goes through t(), and t() through [branded]: in a Sedate build "Tiviate" becomes "Sedate TV" in every
 * language, with the word endings some languages add (Finnish "Tiviaten" becomes "Sedate TV:n"). The sentences in
 * [KEEP_TIVIATE] are about the original project, so they keep its name.
 *
 * What stays "Tiviate" on purpose, because a box's data or requests depend on it: [DATA_NAME] (backups, the backup
 * folder and file names, the User-Agent), the sync file name, preference keys, databases and the Kotlin package.
 */
object SedateText {
    const val NAME = "Sedate TV"

    /** Where Sedate TV's source and releases are (the updater asks this repository). */
    const val SOURCE_URL = "github.com/rburns51/tiviate"

    /** The original project, credited in Settings → About. */
    const val ORIGINAL_URL = "github.com/Amitk2108/tiviate"

    /** About: the credit under the app's name (%s: Tiviate's developer). */
    const val CREDIT = "Sedate TV is a fork of Tiviate by %s, used under GPL-3.0."

    /** About: the heading over Tiviate's developer's own donation links. */
    const val SUPPORT = "Support Tiviate's developer"

    /** About: under [SUPPORT] (%s: Tiviate's developer). The money goes to him, and the text says so. */
    const val SUPPORT_CAPTION = "Tiviate is free. Donations here go to its developer, %s, not to Sedate TV."

    /** English texts that keep the name Tiviate in Sedate builds: credit and facts about the original project. */
    val KEEP_TIVIATE: Set<String> = setOf(CREDIT, SUPPORT, SUPPORT_CAPTION)

    /** "Tiviate" (or Slovenian "Tiviat-") with any ending joined to it: an apostrophe, a hyphen or letters. */
    private val NAMED = Regex("""Tiviate?(['’-]?[\p{L}\p{M}]*)""")

    /** [text] (the translation of [english] into [language]) with Sedate TV's name in place of Tiviate's. */
    fun brand(text: String, english: String, language: String): String =
        if (english in KEEP_TIVIATE || !text.contains("Tiviat")) text
        else NAMED.replace(text) { NAME + ending(language, it.groupValues[1]) }

    /**
     * The ending a translation joins to the name, rewritten for "Sedate TV". Most languages already use an apostrophe
     * or a hyphen ("Tiviate's", "Tiviate-ის") and keep it; letters joined straight on get the separator the language
     * uses after an abbreviation, and, where the sound changes, the ending of "TV" (said "tee-vee").
     */
    internal fun ending(language: String, ending: String): String {
        if (ending.isEmpty()) return ""
        val first = ending.first()
        return when {
            first == '\'' || first == '’' -> if (language == "tr") "$first" + (TURKISH[ending.drop(1)] ?: ending.drop(1)) else ending
            first == '-' -> if (language == "hu") "-" + (HUNGARIAN[ending.drop(1)] ?: ending.drop(1)) else ending
            first !in 'a'..'z' -> ending // another script's ending (Gujarati) joins as it is
            language == "fi" -> ":" + (FINNISH[ending] ?: ending)
            language == "sv" && ending == "s" -> ":s"
            language == "da" && ending == "s" -> "'s"
            language in setOf("de", "nb") && ending == "s" -> "s"
            language == "sl" -> "-" + (SLOVENIAN[ending] ?: ending)
            else -> "-$ending" // Croatian "Tiviatea" → "Sedate TV-a"
        }
    }

    private val FINNISH = mapOf("n" to "n", "a" to "tä", "ssa" to "ssä", "sta" to "stä", "lle" to "lle", "en" to "hen")
    private val TURKISH = mapOf("e" to "ye", "i" to "yi", "in" to "nin", "inkini" to "ninkini", "te" to "de", "ten" to "den")
    private val HUNGARIAN = mapOf("et" to "t")
    private val SLOVENIAN = mapOf("ovi" to "jevi")

    /** The asset with Sedate TV's own texts in every language: {"de": {"English": "Deutsch", ...}, ...}. */
    const val ASSET = "sedate-i18n.json"

    /** Sedate TV's own texts in [tag]'s language, added to (and winning over) that language's table; none outside Sedate builds. */
    fun translations(context: Context, tag: String): Map<String, String> =
        if (!BuildConfig.SEDATE) emptyMap()
        else runCatching { parse(context.assets.open(ASSET).bufferedReader().use { it.readText() }, tag) }.getOrDefault(emptyMap())

    /**
     * [tag]'s block of the asset. English ("en", and "en-US" on top of it) holds Sedate TV's own English wording, keyed
     * by the text the code asks for, so every other language keeps the translation of that same key.
     */
    internal fun parse(json: String, tag: String): Map<String, String> {
        val root = JSONObject(json)
        fun block(name: String): Map<String, String> {
            val language = root.optJSONObject(name) ?: return emptyMap()
            return language.keys().asSequence().associateWith { language.getString(it) }
        }
        return if (tag == "en-US") block("en") + block(tag) else block(tag)
    }

    /** The key of [english] as worded at one place ([site]) only: see `I18n.t(english, site)`. */
    fun siteKey(english: String, site: String): String = "$english @@$site"
}
