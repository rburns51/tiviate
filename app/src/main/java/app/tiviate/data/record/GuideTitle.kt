package app.tiviate.data.record

/**
 * Sedate box-fixes (P4): a programme title without the guide's decorations, for recording titles and file names. Some
 * guides mark titles with small raised letters ("NFL GameDay Final ᴺᵉʷ", "ᴸᶦᵛᵉ"); a file saved as such carried them.
 * Superscript and modifier letters and digits are taken out, with the spaces around them; the rest stays as it was.
 */
object GuideTitle {
    fun plain(title: String): String {
        val kept = buildString {
            var i = 0
            while (i < title.length) {
                val c = title.codePointAt(i)
                if (!decoration(c)) appendCodePoint(c)
                i += Character.charCount(c)
            }
        }
        val out = kept.replace(Regex("\\s+"), " ").trim()
        return out.ifEmpty { title.trim() }
    }

    private fun decoration(c: Int): Boolean =
        c in 0x02B0..0x02FF || // spacing modifier letters (ʰ ʷ ˡ)
            c in 0x1D2C..0x1D6A || // modifier letters (ᴺ ᵉ ᴸ)
            c in 0x1D9B..0x1DBF || // more modifier letters (ᶦ ᵛ)
            c in 0x2070..0x209F || // superscript and subscript digits and letters (ⁿ ¹)
            c == 0x00B2 || c == 0x00B3 || c == 0x00B9 || // ² ³ ¹
            c in 0xA700..0xA71F // modifier tone letters
}
