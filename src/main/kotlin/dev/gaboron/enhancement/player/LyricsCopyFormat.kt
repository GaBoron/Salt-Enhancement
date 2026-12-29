package dev.gaboron.enhancement.player

import io.github.gaboron.spwhooks.lyrics.LyricRole
import io.github.gaboron.spwhooks.lyrics.LyricSegment
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.stream.XMLOutputFactory
import javax.xml.stream.XMLStreamWriter

internal enum class LyricsCopyFormat(val label: String) {
    LRC("复制为 LRC"),
    ENHANCED_LRC("复制为增强 LRC"),
    TTML("复制为 TTML");

    fun encode(lines: List<ExportLine>): String {
        val rows = lines.filter { it.hasText() }
        if (rows.isEmpty()) return ""
        if (this == TTML) return ttml(rows)
        val voices = rows.flatMap { it.flatten() }.filter { it.text.isNotBlank() }
        val duet = voices.mapNotNull { it.agent }.distinct().size > 1
        return buildList {
            for (line in voices.sortedBy { it.startTime }) {
                val singer = if (duet && line.agent != null) "${line.agent}: " else ""
                val prefix = "[${timestamp(line.startTime)}]$singer"
                val text = if (this@LyricsCopyFormat == ENHANCED_LRC) enhanced(line) else line.text
                for (part in text.lineSequence().filter(String::isNotBlank)) {
                    add(prefix + if (line.role == LyricRole.Background) "($part)" else part)
                }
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

private fun List<LyricSegment>.matchesText(value: String, start: Long, end: Long): Boolean {
    var previousEnd = start
    for (cell in this) {
        if (cell.startTime < previousEnd || cell.endTime <= cell.startTime ||
            (end > start && cell.endTime > end) || cell.text.isEmpty()
        ) return false
        previousEnd = cell.endTime
    }
    return isNotEmpty() && joinToString("") { it.text } == value
}

private fun ExportLine.timedCells(): List<LyricSegment> {
    if (!cells.matchesText(text, startTime, endTime)) return emptyList()
    val timed = cells.flatMap { cell ->
        if (cell.syllables.matchesText(cell.text, cell.startTime, cell.endTime)) cell.syllables else listOf(cell)
    }
    // A single full-length cell represents line timing in SPW.
    val single = timed.singleOrNull()
    return if (single?.startTime == startTime && single.endTime == endTime) emptyList() else timed
}

private fun enhanced(line: ExportLine): String = buildString {
    val cells = line.timedCells()
    if (cells.isEmpty()) {
        append(line.text)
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

private val safeId = Regex("[A-Za-z_][A-Za-z0-9_.-]*")

private fun ttml(lines: List<ExportLine>): String {
    val output = StringWriter()
    val xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(output)
    val agents = lines.flatMap { it.flatten() }.mapNotNull { it.agent }.distinct()
    val generated = generateSequence(1) { it + 1 }.map { "v$it" }.filterNot { it in agents }.iterator()
    val ids = agents.associateWith { name -> if (safeId.matches(name)) name else generated.next() }
    with(xml) {
        writeStartElement("tt")
        writeDefaultNamespace("http://www.w3.org/ns/ttml")
        writeNamespace("ttm", METADATA)
        writeAttribute("xml", XMLConstants.XML_NS_URI, "lang", "")
        writeAttribute("xml", XMLConstants.XML_NS_URI, "space", "preserve")
        if (ids.isNotEmpty()) {
            writeStartElement("head")
            writeStartElement("metadata")
            for ((name, id) in ids) {
                writeStartElement("ttm", "agent", METADATA)
                writeAttribute("xml", XMLConstants.XML_NS_URI, "id", id)
                writeAttribute("type", "person")
                writeStartElement("ttm", "name", METADATA)
                writeCharacters(name.replace(invalidXml, ""))
                writeEndElement()
                writeEndElement()
            }
            writeEndElement()
            writeEndElement()
        }
        writeStartElement("body")
        writeStartElement("div")
        for (line in lines) {
            writeCharacters("\n")
            writeLine(line, ids, "p")
        }
        writeCharacters("\n")
        writeEndDocument()
        close()
    }
    return output.toString()
}

private fun XMLStreamWriter.writeLine(line: ExportLine, ids: Map<String, String>, element: String) {
    // A parent time interval clips its descendants. Keep the vocal's own interval on a nested span.
    val start = line.flatten().minOf { it.startTime }
    val end = line.flatten().maxOf { it.endTime }
    startTimed(element, start, end)
    val role = when (line.role) {
        LyricRole.Translation -> "x-translation"
        LyricRole.Romanization -> "x-roman"
        LyricRole.Background -> "x-bg"
        LyricRole.Unknown -> "x-subtext"
        LyricRole.Main -> null
    }
    if (role != null) writeAttribute("ttm", METADATA, "role", role)
    line.agent?.let { writeAttribute("ttm", METADATA, "agent", ids.getValue(it)) }
    line.language?.let { writeAttribute("xml", XMLConstants.XML_NS_URI, "lang", it.replace(invalidXml, "")) }
    val wrap = (start != line.startTime || end != line.endTime) && line.text.isNotBlank()
    if (wrap) startTimed("span", line.startTime, line.endTime)
    val cells = line.timedCells()
    if (cells.isEmpty()) writeCharacters(line.text.replace(invalidXml, ""))
    for (cell in cells) {
        startTimed("span", cell.startTime, cell.endTime)
        writeCharacters(cell.text.replace(invalidXml, ""))
        writeEndElement()
    }
    if (wrap) writeEndElement()
    for (child in line.children) writeLine(child, ids, "span")
    writeEndElement()
}

private fun XMLStreamWriter.startTimed(name: String, start: Long, end: Long) {
    writeStartElement(name)
    writeAttribute("begin", timestamp(start, hours = true))
    if (end > start.coerceAtLeast(0)) writeAttribute("end", timestamp(end, hours = true))
}
