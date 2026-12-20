@file:OptIn(
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.popup.PopupMenuScope
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.StringSelection
import java.lang.reflect.Method

internal class LyricsCopyMenu(
    private val warn: (String) -> Unit,
    private val lyrics: () -> List<LyricsLine> = { WorkshopApi.playback.getLyricsLines() },
    private val clipboard: () -> Clipboard = { Toolkit.getDefaultToolkit().systemClipboard },
) : AutoCloseable {
    private var hook: AutoCloseable? = null
    @Volatile private var closed = false

    fun install(registrar: HookRegistrar) {
        val method = lyricsSubmenu()
        hook = registrar.hookMethod(method.declaringClass.name, method.name, method.parameterTypes.map { it.name }, 50) {
            after { call ->
                if (closed || call.throwable != null || call.isOriginalSkipped) return@after
                appendFormats(call.args[2] as PopupMenuScope, call.args[1] as Boolean)
            }
        }
    }

    internal fun appendFormats(scope: PopupMenuScope, canCopy: Boolean) {
        val lines = if (canCopy) lyrics() else emptyList()
        val enabled = lines.any { it.hasText() }
        for (format in LyricsCopyFormat.entries) {
            scope.item(
                text = { Text(format.label) },
                enabled = enabled,
                onClick = { if (!closed && enabled) copy(format, lines) }
            )
        }
    }

    private fun copy(format: LyricsCopyFormat, lines: List<LyricsLine>) {
        try {
            val text = format.encode(lines)
            // The submenu can outlive the song or a reload of its lyrics.
            if (closed) return
            if (text.isBlank() || lyrics() != lines) {
                warn("歌词已变化，请重新打开「更多歌词操作」。")
                return
            }
            clipboard().setContents(StringSelection(text), null)
        } catch (failure: Exception) {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "复制歌词失败", failure)
            warn("无法复制歌词，请稍后重试。")
        }
    }

    override fun close() {
        closed = true
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除歌词复制菜单 Hook", it)
        }
    }
}

// The native submenu captures the SPL action and its enabled flag. Append to its
// scope after SPW has added the original item, leaving the rest of the flyout intact.
internal fun lyricsSubmenu(): Method = with(DesktopUi(WorkshopApi::class.java, "player.popup")) {
    val menu = marked("PlayerMoreMenuFlyout")
    val parameters = listOf(Function0::class.java, Boolean::class.java, PopupMenuScope::class.java)
    menu.target().declaringClass.declaredMethods.single {
        it.parameterTypes.toList() == parameters && it.returnType == Unit::class.java
    }
}
