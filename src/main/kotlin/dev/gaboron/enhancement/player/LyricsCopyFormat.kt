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
        val voices = ArrayList<ExportLine>(rows.size)
        val agents = mutableSetOf<String>()
        for (row in rows) {
            row.visit { line ->
                if (line.text.isNotBlank()) {
                    voices.add(line)
                    line.agent?.let(agents::add)
                }
            }
        }
        voices.sortBy { it.startTime }
        val enhanced = this == ENHANCED_LRC
        return buildString {
            for (line in voices) {
                val background = line.role == LyricRole.Background
                fun beginLine() {
                    if (isNotEmpty()) append('\n')
                    append('[').appendTimestamp(line.startTime).append(']')
                    if (agents.size > 1 && line.agent != null) append(line.agent).append(": ")
                    if (background) append('(')
                }
                if ('\n' !in line.text && '\r' !in line.text) {
                    beginLine()
                    if (enhanced) appendEnhanced(line) else append(line.text)
                    if (background) append(')')
                } else {
                    // Timing markers belong to the original text before splitting physical lines.
                    val text = if (enhanced) buildString { appendEnhanced(line) } else line.text
                    for (part in text.lineSequence()) {
                        if (part.isBlank()) continue
                        beginLine()
                        append(part)
                        if (background) append(')')
                    }
                }
            }
        }
    }
}

private fun StringBuilder.appendTimestamp(ms: Long, hours: Boolean = false): StringBuilder {
    val time = ms.coerceAtLeast(0)
    val minutes = time / 60_000
    if (hours) {
        appendTwoDigits(minutes / 60)
        append(':')
    }
    appendTwoDigits(if (hours) minutes % 60 else minutes)
    append(':')
    appendTwoDigits(time / 1000 % 60)
    append('.').append(time / 100 % 10)
    appendTwoDigits(time % 100)
    return this
}

private fun StringBuilder.appendTwoDigits(value: Long) {
    if (value < 10) append('0')
    append(value)
}

private fun timestamp(ms: Long) = buildString(12) { appendTimestamp(ms, hours = true) }

private fun List<LyricSegment>.matchesText(value: String, start: Long, end: Long): Boolean {
    var previousEnd = start
    var offset = 0
    for (cell in this) {
        if (cell.startTime < previousEnd || cell.endTime <= cell.startTime ||
            (end > start && cell.endTime > end) || cell.text.isEmpty() ||
            !value.startsWith(cell.text, offset)
        ) return false
        offset += cell.text.length
        previousEnd = cell.endTime
    }
    return isNotEmpty() && offset == value.length
}

private fun ExportLine.timedCells(): List<LyricSegment> {
    if (!cells.matchesText(text, startTime, endTime)) return emptyList()
    // Most lines already contain individual words. Copy only when expanding syllables.
    var expanded: ArrayList<LyricSegment>? = null
    for ((index, cell) in cells.withIndex()) {
        if (cell.syllables.isNotEmpty() && cell.syllables.matchesText(cell.text, cell.startTime, cell.endTime)) {
            if (expanded == null) {
                expanded = ArrayList(cells.size)
                for (i in 0 until index) expanded.add(cells[i])
            }
            expanded.addAll(cell.syllables)
        } else {
            expanded?.add(cell)
        }
    }
    val timed = expanded ?: cells
    // A single full-length cell represents line timing in SPW.
    val single = timed.singleOrNull()
    return if (single?.startTime == startTime && single.endTime == endTime) emptyList() else timed
}

private fun StringBuilder.appendEnhanced(line: ExportLine) {
    val cells = line.timedCells()
    if (cells.isEmpty()) {
        append(line.text)
        if (line.endTime > line.startTime) append('<').appendTimestamp(line.endTime).append('>')
        return
    }
    for ((index, cell) in cells.withIndex()) {
        append('<').appendTimestamp(cell.startTime).append('>').append(cell.text)
        // A second marker before the next word preserves a pause between words.
        if (cell.endTime != cells.getOrNull(index + 1)?.startTime) {
            append('<').appendTimestamp(cell.endTime).append('>')
        }
    }
}

private const val METADATA = "http://www.w3.org/ns/ttml#metadata"
private val invalidXml = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\uD800-\\uDFFF\\uFFFE\\uFFFF]")

// Most cells contain only printable characters. Let the XML regex handle controls
// and surrogate pairs so supplementary characters survive unchanged.
private fun String.xmlText(): String {
    for (ch in this) {
        if (ch < ' ' || ch.isSurrogate() || ch >= '\uFFFE') return replace(invalidXml, "")
    }
    return this
}

private val safeId = Regex("[A-Za-z_][A-Za-z0-9_.-]*")

private fun ttml(lines: List<ExportLine>): String {
    val output = StringWriter()
    val xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(output)
    val agents = linkedSetOf<String>()
    for (line in lines) line.visit { it.agent?.let(agents::add) }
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
                writeCharacters(name.xmlText())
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
    var start = line.startTime
    var end = line.endTime
    if (line.children.isNotEmpty()) {
        line.visit {
            start = minOf(start, it.startTime)
            end = maxOf(end, it.endTime)
        }
    }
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
    line.language?.let { writeAttribute("xml", XMLConstants.XML_NS_URI, "lang", it.xmlText()) }
    val wrap = (start != line.startTime || end != line.endTime) && line.text.isNotBlank()
    if (wrap) startTimed("span", line.startTime, line.endTime)
    val cells = line.timedCells()
    if (cells.isEmpty()) writeCharacters(line.text.xmlText())
    for (cell in cells) {
        startTimed("span", cell.startTime, cell.endTime)
        writeCharacters(cell.text.xmlText())
        writeEndElement()
    }
    if (wrap) writeEndElement()
    for (child in line.children) writeLine(child, ids, "span")
    writeEndElement()
}

private fun XMLStreamWriter.startTimed(name: String, start: Long, end: Long) {
    writeStartElement(name)
    writeAttribute("begin", timestamp(start))
    if (end > start.coerceAtLeast(0)) writeAttribute("end", timestamp(end))
}
