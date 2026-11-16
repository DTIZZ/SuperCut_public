package com.supercut.app.session

import com.supercut.app.edl.TimeRangeUs

/**
 * Pure session state snapshot for process-death / configuration-change restoration.
 */
data class SessionSnapshot(
    val sourceUriString: String,
    val treeUriString: String? = null,
    val durationUs: Long,
    val cuts: List<TimeRangeUs>,
    val playheadUs: Long,
    val exportModeName: String
)

/**
 * Pure Kotlin serializer/deserializer for [SessionSnapshot] with zero Android or
 * external JSON dependencies so it runs reliably in plain JVM unit tests.
 */
object SessionCodec {

    private const val HEADER = "QC_SESSION_V1"

    fun encode(snapshot: SessionSnapshot): String {
        val sb = StringBuilder()
        sb.append(HEADER).append('\n')
        sb.append("source=").append(escape(snapshot.sourceUriString)).append('\n')
        if (snapshot.treeUriString != null) {
            sb.append("tree=").append(escape(snapshot.treeUriString)).append('\n')
        }
        sb.append("durationUs=").append(snapshot.durationUs.coerceAtLeast(0L)).append('\n')
        sb.append("playheadUs=").append(snapshot.playheadUs.coerceAtLeast(0L)).append('\n')
        sb.append("mode=").append(escape(snapshot.exportModeName)).append('\n')
        for (cut in snapshot.cuts) {
            sb.append("cut=").append(cut.startUs).append(':').append(cut.endUs).append('\n')
        }
        return sb.toString()
    }

    fun decode(raw: String?): SessionSnapshot? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.lineSequence().map { it.trimEnd('\r') }.toList()
        if (lines.firstOrNull() != HEADER) return null

        var sourceUri: String? = null
        var treeUri: String? = null
        var durationUs = 0L
        var playheadUs = 0L
        var exportModeName = "FAST_STREAM_COPY"
        val cuts = mutableListOf<TimeRangeUs>()

        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isBlank()) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx)
            val value = line.substring(eqIdx + 1)
            when (key) {
                "source" -> sourceUri = unescape(value).takeIf { it.isNotBlank() }
                "tree" -> treeUri = unescape(value).takeIf { it.isNotBlank() }
                "durationUs" -> durationUs = (value.toLongOrNull() ?: 0L).coerceAtLeast(0L)
                "playheadUs" -> playheadUs = (value.toLongOrNull() ?: 0L).coerceAtLeast(0L)
                "mode" -> exportModeName = unescape(value).ifBlank { "FAST_STREAM_COPY" }
                "cut" -> {
                    val parts = value.split(':')
                    if (parts.size == 2) {
                        val s = parts[0].toLongOrNull()
                        val e = parts[1].toLongOrNull()
                        if (s != null && e != null && s >= 0L && e > s) {
                            cuts.add(TimeRangeUs(s, e))
                        }
                    }
                }
            }
        }

        val validSource = sourceUri ?: return null
        return SessionSnapshot(
            sourceUriString = validSource,
            treeUriString = treeUri,
            durationUs = durationUs,
            cuts = cuts,
            playheadUs = playheadUs.coerceIn(0L, durationUs),
            exportModeName = exportModeName
        )
    }

    private fun escape(input: String): String =
        input.replace("%", "%25")
            .replace("\n", "%0A")
            .replace("\r", "%0D")

    private fun unescape(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            if (input[i] == '%' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3)
                when (hex.uppercase()) {
                    "25" -> { out.append('%'); i += 3; continue }
                    "0A" -> { out.append('\n'); i += 3; continue }
                    "0D" -> { out.append('\r'); i += 3; continue }
                }
            }
            out.append(input[i])
            i++
        }
        return out.toString()
    }
}
