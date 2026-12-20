package app.tiviate.core.xmltv

data class XmltvChannel(val id: String, val displayNames: List<String>, val iconUrl: String?)

data class XmltvProgramme(
    val channelId: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val subtitle: String?,
    val description: String?,
    /** Every `<category>`, joined with [CATEGORY_SEPARATOR]. */
    val category: String?,
    val iconUrl: String?,
    val episode: String?,
    /** `<new/>`: a first showing (the guide marks it "New"). */
    val isNew: Boolean = false,
    /** `<live/>`: shown as it happens (a game, but also a live studio show or newscast). */
    val isLive: Boolean = false,
    /** `<episode-num system="event_uid">`: the game's id in the guide ("s:20~l:28~e:401873139"). */
    val eventUid: String? = null,
) {
    companion object { const val CATEGORY_SEPARATOR = "\u001F" }
}

/** Receives parse results. [wantsChannel] lets the consumer skip programmes for channels it doesn't have. */
interface XmltvHandler {
    fun onChannel(c: XmltvChannel)
    fun wantsChannel(channelId: String): Boolean
    fun onProgramme(p: XmltvProgramme)
}
