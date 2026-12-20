package app.tiviate.diag

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sedate TV (playback-diag): the playback records as a section of the log that "Send logs" shares (only when the viewer
 * shares it; never by itself). English, one line per record, newest first. The playlist and the channel's key in it are
 * left out; the link is only its scheme and the box's own server code (see [Redact]).
 */
object RecordExport {
    fun text(records: List<PlaybackRecord>, nowMs: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        val summary = RecordSummary.of(records, nowMs)
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }
        return buildString {
            append("Playback records (kept on this box: newest first, at most 300 or 14 days; links reduced to their type and a code for the server)\n")
            append("Last 24 hours: ${summary.starts} starts, median first picture ${summary.medianFirstPictureMs?.let { "$it ms" } ?: "none"}, ${summary.problems} problems\n")
            if (records.isEmpty()) append("No records.\n")
            for (r in records) append(stamp.format(Date(r.atMs))).append(' ').append(line(r)).append('\n')
        }
    }

    /** One record in a line: "name=value" pairs, only those known. */
    fun line(r: PlaybackRecord): String = listOfNotNull(
        "kind=${r.kind.name.lowercase(Locale.ROOT)}",
        r.channel?.let { "channel=\"${it.replace('"', '\'')}\"" },
        r.number?.let { "number=$it" },
        r.tile?.let { "tile=$it" },
        r.scheme?.let { "link=$it" + (r.linkTag?.let { tag -> " server=$tag" } ?: "") },
        r.container?.let { "container=$it" },
        r.videoCodec?.let { "video=$it" },
        r.audioCodec?.let { "audio=\"$it\"" },
        if (r.width != null && r.height != null) "size=${r.width}x${r.height}" else null,
        r.frameRate?.let { "fps=${"%.2f".format(Locale.ROOT, it)}" },
        r.interlaced?.let { if (it) "interlaced" else "progressive" },
        r.bitrateKbps?.let { "kbps=$it" + if (r.bitrateMeasured) "(measured)" else "" },
        r.decoder?.let { "decoder=$it" + when (r.hardware) { true -> "(hardware)"; false -> "(software)"; null -> "" } },
        r.decoderReason?.let { "decoder_reason=${it.name.lowercase(Locale.ROOT)}" },
        "fallback".takeIf { r.fellBack },
        "tunneling".takeIf { r.tunnelling },
        r.frameRateMatch?.let { "refresh_match=${it.lowercase(Locale.ROOT)}" },
        "rewind=${if (r.rewind) "on" else "off"}",
        "catch_up".takeIf { r.catchUp },
        r.firstDataMs?.let { "first_data_ms=$it" },
        r.firstPictureMs?.let { "first_picture_ms=$it" },
        r.firstSoundMs?.let { "first_sound_ms=$it" },
        "no_video".takeIf { r.audioOnly },
        r.bufferedAtPictureMs?.let { "buffered_at_picture_ms=$it" },
        "dropped=${r.droppedFrames}/${r.droppedFrames + r.renderedFrames}",
        "rebuffers=${r.rebuffers}(${r.rebufferMs} ms)",
        "reconnects=${r.reconnects}" + (r.reconnectReasons?.let { "($it)" } ?: ""),
        "ended=${r.ended.name.lowercase(Locale.ROOT)}",
        r.errorText?.let { "error=\"${it.replace('"', '\'')}\"" },
        "played_s=${r.playedMs / 1000}",
        ProblemRules.classify(r)?.let { "PROBLEM=\"${it.text}\"" },
    ).joinToString(" ")
}
