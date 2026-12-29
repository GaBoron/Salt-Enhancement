package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import io.github.gaboron.spwhooks.lyrics.LyricRole
import io.github.gaboron.spwhooks.lyrics.LyricSegment
import io.github.gaboron.spwhooks.lyrics.StructuredLyricLine

internal data class ExportLyrics(val trackId: String?, val lines: List<ExportLine>)

internal data class ExportLine(
    val startTime: Long,
    val endTime: Long,
    val text: String,
    val cells: List<LyricSegment> = emptyList(),
    val role: LyricRole = LyricRole.Main,
    val agent: String? = null,
    val language: String? = null,
    val children: List<ExportLine> = emptyList(),
) {
    fun hasText(): Boolean = text.isNotBlank() || children.any { it.hasText() }

    fun flatten(): Sequence<ExportLine> = sequence {
        yield(this@ExportLine)
        children.forEach { yieldAll(it.flatten()) }
    }
}

internal fun exportLyrics(publicLines: List<LyricsLine>): ExportLyrics {
    var id: String? = null
    if (publicLines.isEmpty()) return ExportLyrics(null, emptyList())
    try {
        val media = PlayerLyrics.media().value
        if (media != null) {
            id = PlayerLyrics.trackId(media)
            val rows = PlayerLyrics.structuredLines(id, PlayerLyrics.content().value)
            // The public snapshot and the document are read separately during track changes.
            if (rows.isNotEmpty() && rows.size == publicLines.size && rows.indices.all { index ->
                    val row = rows[index]
                    val line = publicLines[index]
                    row.startTime == line.startTime && row.cells.joinToString("") { it.text } == line.pureMainText
                }
            ) return ExportLyrics(id, rows.map { it.toExportLine() })
        }
    } catch (_: LinkageError) {
        // The host may lack the metadata reader.
    } catch (_: Exception) {
        // Reject incomplete or ambiguous bindings.
    }
    return ExportLyrics(id, publicLines.map { line ->
        ExportLine(
            line.startTime, line.endTime, line.pureMainText,
            line.lyricsCells.map { LyricSegment(it.startTime, it.endTime, it.text) },
            children = unclassified(line.startTime, line.pureSubText),
        )
    })
}

private fun unclassified(start: Long, text: String?) =
    if (text.isNullOrBlank()) emptyList() else listOf(ExportLine(start, start, text, role = LyricRole.Unknown))

internal fun StructuredLyricLine.toExportLine(): ExportLine {
    val children = secondaryLines.map { it.toExportLine() }.filter { it.hasText() }
    val extra = if (children.isEmpty()) pureSubText else {
        // Some sources expose only part of the secondary text as structured lines.
        val known = children.flatMap { it.text.lines() }.map { it.trim() }.toSet()
        pureSubText?.lines()?.filterNot { it.trim() in known }?.joinToString("\n")
    }
    return ExportLine(
        startTime, endTime, cells.joinToString("") { it.text }, cells, role,
        agent?.takeIf { it.isNotBlank() }, language?.takeIf { it.isNotBlank() },
        children + unclassified(startTime, extra),
    )
}

internal fun plainLyrics(lines: List<LyricsLine>) = lines.flatMap { line ->
    listOf(line.pureMainText) + line.pureSubText.orEmpty().lines()
}.filter { it.isNotBlank() }.joinToString("\n")
