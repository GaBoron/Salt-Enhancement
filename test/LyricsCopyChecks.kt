@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.popup.PopupMenuScope
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine.Cell
import dev.gaboron.enhancement.ui.WorkshopUi
import io.github.gaboron.spwhooks.lyrics.LyricRole
import io.github.gaboron.spwhooks.lyrics.LyricSegment
import io.github.gaboron.spwhooks.lyrics.StructuredLyricLine
import org.w3c.dom.Element
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import javax.xml.parsers.DocumentBuilderFactory

private class Action(val text: @Composable () -> Unit, val click: () -> Unit, val enabled: Boolean)

fun main() {
    val method = lyricsSubmenu()
    WorkshopUi.checkMethods(method)
    check(method.trySetAccessible())
    val clipboard = Clipboard("test")
    fun pasted() = clipboard.getData(DataFlavor.stringFlavor) as String
    val warnings = mutableListOf<String>()
    val sample = listOf(
        LyricsLine(1200, 2200, listOf(Cell(1200, 1500, "Hi "), Cell(1700, 2200, "& 🎵")), "Hi & 🎵", "你好\nni hao"),
        LyricsLine(3000, 4000, listOf(Cell(3000, 4000, "尾声")), "尾声", null)
    )
    var lyrics = exportLyrics(sample)
    val menu = LyricsCopyMenu({ warnings.add(it) }, { lyrics }, { clipboard })
    var nativeCalls = 0
    val onAction: (Any?) -> Unit = { nativeCalls++ }
    fun actions(enabled: Boolean): List<Action> {
        val content: PopupMenuScope.() -> Unit = {
            method.invoke(null, enabled, enabled, enabled, null, onAction, this)
            menu.appendFormats(this, enabled)
        }
        val builder = Class.forName("com.moriafly.salt.ui.popup.PopupMenuScopeKt")
            .getMethod("buildMenuEntries", Function1::class.java)
        return (builder.invoke(null, content) as List<*>).mapNotNull { entry ->
            val type = checkNotNull(entry).javaClass
            val getText = type.methods.firstOrNull { it.name == "getText" } ?: return@mapNotNull null
            check(type.getMethod("getCloseOnClick").invoke(entry) == true)
            @Suppress("UNCHECKED_CAST")
            Action(
                getText.invoke(entry) as @Composable () -> Unit,
                type.getMethod("getOnClick").invoke(entry) as () -> Unit,
                type.getMethod("getEnabled").invoke(entry) as Boolean
            )
        }
    }
    val disabledActions = actions(false)
    val appendedDisabled = disabledActions.takeLast(3)
    check(appendedDisabled.none { it.enabled })
    val items = actions(true)
    val appended = items.takeLast(3)
    val nativeSpl = items[items.size - 4]
    check(items.size >= 5 && nativeSpl.enabled && appended.all { it.enabled })
    nativeSpl.click()
    check(nativeCalls == 1)
    checkLabels(items.takeLast(5))
    check(plainLyrics(sample) == "Hi & 🎵\n你好\nni hao\n尾声")
    appended[0].click()
    check(pasted() == "[00:01.200]Hi & 🎵\n[00:01.200]你好\n[00:01.200]ni hao\n[00:03.000]尾声")
    appended[1].click()
    check(pasted() == "[00:01.200]<00:01.200>Hi <00:01.500><00:01.700>& 🎵<00:02.200>\n" +
        "[00:01.200]你好\n[00:01.200]ni hao\n[00:03.000]尾声<00:04.000>")
    appended[2].click()
    val xml = pasted()
    checkTtml(xml)
    check(warnings.isEmpty())

    lyrics = exportLyrics(emptyList())
    check(actions(true).takeLast(3).none { it.enabled })
    lyrics = exportLyrics(sample.drop(1))
    appended[0].click()
    check(warnings.size == 1 && pasted() == xml)
    lyrics = exportLyrics(sample)
    menu.close()
    appended[0].click()
    check(pasted() == xml && nativeCalls == 1)
    val mismatched = sample.first().copy(pureMainText = "不同正文", pureSubText = null)
    check(LyricsCopyFormat.ENHANCED_LRC.encode(exportLyrics(listOf(mismatched)).lines) == "[00:01.200]不同正文<00:02.200>")
    checkStructuredLyrics()
    checkExportBoundaries()
    println("Checked Workshop hook, native SPL action, copy formats, stale lyrics and disabled actions")
}

private fun checkLabels(actions: List<Action>) {
    val scene = ImageComposeScene(480, 320) {
        SaltTheme { Column { actions.forEach { it.text() } } }
    }
    try {
        repeat(3) { scene.render().close() }
        val labels = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false).flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        }
        check("SPL" in labels[1] && "复制为纯文本" !in labels) { labels }
        check(labels.takeLast(3) == listOf("复制为 LRC", "复制为增强 LRC", "复制为 TTML")) { labels }
    } finally {
        scene.close()
    }
}

private fun checkTtml(xml: String) {
    val document = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder().parse(xml.byteInputStream())
    val rows = document.getElementsByTagNameNS("http://www.w3.org/ns/ttml", "p")
    check(rows.length == 2 && rows.item(1).textContent == "尾声")
    val first = rows.item(0) as Element
    check(first.getAttribute("begin") == "00:00:01.200" && first.getAttribute("end") == "00:00:02.200")
    val spans = first.getElementsByTagName("span")
    check(spans.length == 3 && spans.item(0).textContent == "Hi ")
    val word = spans.item(1) as Element
    check(word.getAttribute("begin") == "00:00:01.700" && word.textContent == "& 🎵")
    val sub = spans.item(2) as Element
    check(sub.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role") == "x-subtext")
    check(sub.textContent == "你好\nni hao")
}

private fun checkStructuredLyrics() {
    fun row(role: LyricRole, text: String, start: Long, end: Long, agent: String? = null) =
        StructuredLyricLine(start, end, listOf(LyricSegment(start, end, text)), role, agent, null, emptyList(), null)

    val translation = row(LyricRole.Translation, "翻译", 100, 700).copy(language = "zh-Hans")
    val roman = row(LyricRole.Romanization, "ab", 100, 700).copy(
        cells = listOf(LyricSegment(100, 700, "ab", listOf(
            LyricSegment(100, 300, "a"), LyricSegment(400, 700, "b"),
        )))
    )
    val backing = row(LyricRole.Background, "echo", 500, 900, "v2").copy(
        secondaryLines = listOf(row(LyricRole.Translation, "回声", 500, 900))
    )
    val main = row(LyricRole.Main, "AB", 100, 700, "v1").copy(
        secondaryLines = listOf(translation, roman, backing), pureSubText = "翻译\nab"
    )
    val partial = main.copy(pureSubText = "翻译\nextra").toExportLine()
    check(partial.children.last().role == LyricRole.Unknown && partial.children.last().text == "extra")
    val lines = listOf(main.toExportLine(), row(LyricRole.Main, "CD", 800, 1200, "v2").toExportLine())
    val lrc = LyricsCopyFormat.LRC.encode(lines)
    check(lrc.lines() == listOf(
        "[00:00.100]v1: AB", "[00:00.100]翻译", "[00:00.100]ab",
        "[00:00.500]v2: (echo)", "[00:00.500]回声", "[00:00.800]v2: CD"
    )) { lrc }
    val enhanced = LyricsCopyFormat.ENHANCED_LRC.encode(lines)
    check("[00:00.100]<00:00.100>a<00:00.300><00:00.400>b<00:00.700>" in enhanced)
    val xml = LyricsCopyFormat.TTML.encode(lines)
    val document = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder().parse(xml.byteInputStream())
    val paragraphs = document.getElementsByTagName("p")
    val first = paragraphs.item(0) as Element
    check(first.getAttribute("end") == "00:00:00.900")
    check((first.firstChild as Element).getAttribute("end") == "00:00:00.700")
    check(document.getElementsByTagName("ttm:agent").length == 2)
    check(first.getAttribute("ttm:agent") == "v1")
    check((paragraphs.item(1) as Element).getAttribute("ttm:agent") == "v2")
    val spans = first.getElementsByTagName("span")
    val roles = (0 until spans.length).map { spans.item(it) as Element }.filter { it.hasAttribute("ttm:role") }
    check(roles.map { it.getAttribute("ttm:role") } == listOf("x-translation", "x-roman", "x-bg", "x-translation"))
    check(roles.first().getAttribute("xml:lang") == "zh-Hans")
    check((roles[1].lastChild as Element).getAttribute("begin") == "00:00:00.400")
    check(roles[2].getAttribute("ttm:agent") == "v2" && roles.last().parentNode == roles[2])
}

private fun checkExportBoundaries() {
    val start = 6_000_005L
    val line = ExportLine(start, start + 400, "abcd", listOf(
        LyricSegment(start, start + 100, "a"),
        LyricSegment(start + 100, start + 300, "bc", listOf(
            LyricSegment(start + 100, start + 200, "b"),
            LyricSegment(start + 200, start + 300, "c"),
        )),
        LyricSegment(start + 300, start + 400, "d"),
    ))
    val enhanced = LyricsCopyFormat.ENHANCED_LRC
    check(enhanced.encode(listOf(line)) ==
        "[100:00.005]<100:00.005>a<100:00.105>b<100:00.205>c<100:00.305>d<100:00.405>")
    check(enhanced.encode(listOf(line.copy(text = "abcde"))) == "[100:00.005]abcde<100:00.405>")
    val multiline = ExportLine(-1, 9, "x\r\n\ny", role = LyricRole.Background)
    check(enhanced.encode(listOf(multiline)) == "[00:00.000](x)\n[00:00.000](y<00:00.009>)")
    val xml = LyricsCopyFormat.TTML.encode(listOf(line.copy(text = "a\u0001&🎵")))
    check("begin=\"01:40:00.005\"" in xml && "a&amp;🎵" in xml)
}
