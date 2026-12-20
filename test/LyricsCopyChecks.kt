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
import org.w3c.dom.Element
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import javax.xml.parsers.DocumentBuilderFactory

private class Action(val text: @Composable () -> Unit, val click: () -> Unit, val enabled: Boolean)

fun main() {
    val submenu = lyricsSubmenu()
    WorkshopUi.checkMethods(submenu)
    check(submenu.trySetAccessible())
    val clipboard = Clipboard("test")
    fun pasted() = clipboard.getData(DataFlavor.stringFlavor) as String
    val warnings = mutableListOf<String>()
    val sample = listOf(
        LyricsLine(1200, 2200, listOf(Cell(1200, 1500, "Hi "), Cell(1700, 2200, "& 🎵")), "Hi & 🎵", "你好\nni hao"),
        LyricsLine(3000, 4000, listOf(Cell(3000, 4000, "尾声")), "尾声", null)
    )
    var lyrics = sample
    val menu = LyricsCopyMenu({ warnings.add(it) }, { lyrics }, { clipboard })
    var nativeCalls = 0
    val original: () -> Unit = { nativeCalls++ }
    fun actions(enabled: Boolean): List<Action> {
        val content: PopupMenuScope.() -> Unit = {
            submenu.invoke(null, original, enabled, this)
            menu.appendFormats(this, enabled)
        }
        val builder = Class.forName("com.moriafly.salt.ui.popup.PopupMenuScopeKt")
            .getMethod("buildMenuEntries", Function1::class.java)
        return (builder.invoke(null, content) as List<*>).map { entry ->
            val type = checkNotNull(entry).javaClass
            check(type.getMethod("getCloseOnClick").invoke(entry) == true)
            @Suppress("UNCHECKED_CAST")
            Action(
                type.getMethod("getText").invoke(entry) as @Composable () -> Unit,
                type.getMethod("getOnClick").invoke(entry) as () -> Unit,
                type.getMethod("getEnabled").invoke(entry) as Boolean
            )
        }
    }
    check(actions(false).none { it.enabled })
    val items = actions(true)
    check(items.size == 5 && items.all { it.enabled })
    items.first().click()
    check(nativeCalls == 1)
    checkLabels(items)
    items[1].click()
    check(pasted() == "Hi & 🎵\n你好\nni hao\n尾声")
    items[2].click()
    check(pasted() == "[00:01.200]Hi & 🎵\n[00:01.200]你好\n[00:01.200]ni hao\n[00:03.000]尾声")
    items[3].click()
    check(pasted() == "[00:01.200]<00:01.200>Hi <00:01.500><00:01.700>& 🎵<00:02.200>\n" +
        "[00:01.200]你好\n[00:01.200]ni hao\n[00:03.000]尾声<00:04.000>")
    items[4].click()
    val xml = pasted()
    checkTtml(xml)
    check(warnings.isEmpty())

    lyrics = emptyList()
    check(actions(true).drop(1).none { it.enabled })
    lyrics = sample.drop(1)
    items[1].click()
    check(warnings.size == 1 && pasted() == xml)
    lyrics = sample
    menu.close()
    items[1].click()
    check(pasted() == xml && nativeCalls == 1)
    val mismatched = sample.first().copy(pureMainText = "不同正文", pureSubText = null)
    check(LyricsCopyFormat.ENHANCED_LRC.encode(listOf(mismatched)) == "[00:01.200]不同正文<00:02.200>")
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
        check("SPL" in labels.first())
        check(labels.drop(1) == listOf("复制为纯文本", "复制为 LRC", "复制为增强 LRC", "复制为 TTML")) { labels }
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
    check(sub.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role") == "x-translation")
    check(sub.textContent == "你好\nni hao")
}
