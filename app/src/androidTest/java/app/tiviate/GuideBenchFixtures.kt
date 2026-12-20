package app.tiviate

/**
 * Sedate TV guide benchmark fixtures: [COUNT] channels in groups of 100, each with a logo, and a guide of about
 * 36 hours per channel with shows of mixed lengths (15 minutes to 2 hours). Every 12th channel has no guide.
 */
object GuideBenchFixtures {
    const val COUNT = 2_500
    private val LENGTHS_MIN = intArrayOf(30, 60, 30, 45, 15, 90, 30, 60, 120, 30, 15, 15, 45)

    private fun hasGuide(i: Int) = i % 12 != 0

    fun playlist(url: (String) -> String) = buildString {
        appendLine("""#EXTM3U url-tvg="${url("/huge-epg.xml")}"""")
        for (i in 1..COUNT) {
            val id = if (hasGuide(i)) """ tvg-id="h$i"""" else ""
            appendLine("""#EXTINF:-1$id tvg-chno="$i" tvg-logo="${url("/img/logo_$i.png")}" group-title="Group ${(i - 1) / 100 + 1}",Huge $i""")
            appendLine(url("/hls/master.m3u8") + "?huge=$i")
        }
    }

    fun guide(): String {
        val now = System.currentTimeMillis()
        val slot = 30 * 60_000L
        val from = now - now % slot - 6 * 3_600_000L
        val to = now + 30 * 3_600_000L
        val format = java.text.SimpleDateFormat("yyyyMMddHHmmss Z", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        fun fmt(ms: Long) = format.format(java.util.Date(ms))
        return buildString(24_000_000) {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?><tv>""")
            for (i in 1..COUNT) if (hasGuide(i)) appendLine("""<channel id="h$i"><display-name>Huge $i</display-name></channel>""")
            for (i in 1..COUNT) {
                if (!hasGuide(i)) continue
                var t = from
                var k = i
                while (t < to) {
                    val stop = t + LENGTHS_MIN[k % LENGTHS_MIN.size] * 60_000L
                    appendLine("""<programme start="${fmt(t)}" stop="${fmt(stop)}" channel="h$i"><title>Show $k on $i</title><desc>Episode $k.</desc></programme>""")
                    t = stop
                    k++
                }
            }
            appendLine("</tv>")
        }
    }
}
