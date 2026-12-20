package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

internal fun LyricsLine.hasText() = pureMainText.isNotBlank() || !pureSubText.isNullOrBlank()

internal enum class LyricsCopyFormat(val label: String) {
    TEXT("复制为纯文本"),
    LRC("复制为 LRC"),
    ENHANCED_LRC("复制为增强 LRC"),
    TTML("复制为 TTML");

    fun encode(lines: List<LyricsLine>): String {
        val rows = lines.filter { it.hasText() }
        if (rows.isEmpty()) return ""
        if (this == TTML) return ttml(rows)
        val timed = this != TEXT
        val wordTiming = this == ENHANCED_LRC
        return buildList {
            for (line in rows) {
                val prefix = if (timed) "[${timestamp(line.startTime)}]" else ""
                if (line.pureMainText.isNotBlank()) {
                    val main = if (wordTiming) enhanced(line) else line.pureMainText
                    add(prefix + main)
                }
                line.pureSubText.orEmpty().lineSequence().filter(String::isNotBlank).forEach { add(prefix + it) }
            }
        }.joinToString("\n")
    }
}

private fun timestamp(ms: Long, hours: Boolean = false): String {
    val time = ms.coerceAtLeast(0)
    fun Long.twoDigits() = toString().padStart(2, '0')
    val minutes = time / 60_000
    val clock = if (hours) "${(minutes / 60).twoDigits()}:${(minutes % 60).twoDigits()}" else minutes.twoDigits()
    return "$clock:${(time / 1000 % 60).twoDigits()}.${(time % 1000).toString().padStart(3, '0')}"
}

// SPW represents a line-timed row as a single cell covering the entire line.
// Keep the displayed text if the timing data cannot describe it faithfully.
private fun LyricsLine.timedCells(): List<LyricsLine.Cell> {
    val cells = lyricsCells
    if (cells.isEmpty()) return emptyList()
    val single = cells.singleOrNull()
    if (single != null && single.startTime == startTime && single.endTime == endTime) return emptyList()
    var previousEnd = startTime
    for (cell in cells) {
        if (cell.startTime < previousEnd || cell.endTime <= cell.startTime ||
            cell.endTime > endTime || cell.text.isEmpty()
        ) return emptyList()
        previousEnd = cell.endTime
    }
    return if (cells.joinToString("") { it.text } == pureMainText) cells else emptyList()
}

private fun enhanced(line: LyricsLine): String = buildString {
    val cells = line.timedCells()
    if (cells.isEmpty()) {
        append(line.pureMainText)
        if (line.endTime > line.startTime) append('<').append(timestamp(line.endTime)).append('>')
        return@buildString
    }
    for ((index, cell) in cells.withIndex()) {
        append('<').append(timestamp(cell.startTime)).append('>').append(cell.text)
        // A second marker before the next word preserves a pause between words.
        if (cell.endTime != cells.getOrNull(index + 1)?.startTime) {
            append('<').append(timestamp(cell.endTime)).append('>')
        }
    }
}

private const val METADATA = "http://www.w3.org/ns/ttml#metadata"
private val invalidXml = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uD800-\\uDFFF\\uFFFE\\uFFFF]")

private fun ttml(lines: List<LyricsLine>): String {
    val output = StringWriter()
    val xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(output)
    with(xml) {
        writeStartElement("tt")
        writeDefaultNamespace("http://www.w3.org/ns/ttml")
        writeNamespace("ttm", METADATA)
        writeAttribute("xml", XMLConstants.XML_NS_URI, "lang", "")
        writeAttribute("xml", XMLConstants.XML_NS_URI, "space", "preserve")
        writeStartElement("body")
        writeStartElement("div")
        for (line in lines) {
            writeCharacters("\n")
            startTimed("p", line.startTime, line.endTime)
            val cells = line.timedCells()
            if (cells.isEmpty()) writeCharacters(line.pureMainText.replace(invalidXml, ""))
            for (cell in cells) {
                startTimed("span", cell.startTime, cell.endTime)
                writeCharacters(cell.text.replace(invalidXml, ""))
                writeEndElement()
            }
            // The playback API combines translations and pronunciation in one field.
            line.pureSubText?.takeIf(String::isNotBlank)?.let {
                writeStartElement("span")
                writeAttribute("ttm", METADATA, "role", "x-translation")
                writeCharacters(it.replace(invalidXml, ""))
                writeEndElement()
            }
            writeEndElement()
        }
        writeCharacters("\n")
        writeEndDocument()
        close()
    }
    return output.toString()
}

private fun XMLStreamWriter.startTimed(name: String, start: Long, end: Long) {
    writeStartElement(name)
    writeAttribute("begin", timestamp(start, hours = true))
    if (end > start.coerceAtLeast(0)) writeAttribute("end", timestamp(end, hours = true))
}
