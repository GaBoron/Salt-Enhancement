@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.power

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.awt.LocalAwtWindow
import com.moriafly.salt.ui.BottomSheetState
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import java.awt.Frame
import java.awt.Window
import java.awt.event.HierarchyEvent
import java.awt.event.HierarchyListener
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

internal class PlayerKeepAwake(
    private val warn: (String) -> Unit,
    private val acquire: () -> AutoCloseable = { WindowsPowerRequest() }
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private var hook: AutoCloseable? = null
    private var observer: Observer? = null
    private var request: AutoCloseable? = null
    private var closed = false

    fun install(registrar: HookRegistrar) {
        val site = playerSheetSite()
        hook = registrar.afterComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { Observe(it.arguments[2] as BottomSheetState) }
    }

    @Composable
    internal fun Observe(sheet: BottomSheetState) {
        val window = LocalAwtWindow.current ?: return
        if (!sheet.isFullyExpanded) return
        DisposableEffect(this, window, sheet) {
            val current = Observer(window, sheet)
            attach(current)
            onDispose { detach(current) }
        }
    }

    // Hidden and minimized windows may stop rendering. Release on the window event itself.
    private inner class Observer(val window: Window, private val sheet: BottomSheetState) :
        WindowAdapter(), HierarchyListener {
        override fun windowLostFocus(event: WindowEvent) = update(this, false)
        override fun windowGainedFocus(event: WindowEvent) = refresh()
        override fun windowStateChanged(event: WindowEvent) = refresh()
        override fun hierarchyChanged(event: HierarchyEvent) {
            if (event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L) refresh()
        }

        fun refresh() {
            val minimized = window is Frame && window.extendedState and Frame.ICONIFIED != 0
            update(this, window.isFocused && window.isShowing && !minimized && sheet.isFullyExpanded)
        }
    }

    @Synchronized
    private fun attach(current: Observer) {
        if (closed) return
        observer?.let(::detach)
        observer = current
        current.window.addWindowFocusListener(current)
        current.window.addWindowStateListener(current)
        current.window.addHierarchyListener(current)
        current.refresh()
    }

    private fun detach(current: Observer) {
        synchronized(this) {
            if (observer !== current) return
            observer = null
            release()
        }
        // AWT can dispatch hierarchy changes while holding the component tree lock.
        // Plugin shutdown must not hold our monitor while removing listeners.
        current.window.removeWindowFocusListener(current)
        current.window.removeWindowStateListener(current)
        current.window.removeHierarchyListener(current)
    }

    @Synchronized
    private fun update(current: Observer, foreground: Boolean) {
        if (closed || observer !== current) return
        if (!foreground) return release()
        if (request != null) return
        request = runCatching(acquire).onFailure {
            log.log(System.Logger.Level.WARNING, "无法申请播放页常亮", it)
            warn("无法保持播放页常亮，请检查椒盐日志。")
        }.getOrNull()
    }

    private fun release() {
        val previous = request ?: return
        request = null
        runCatching { previous.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法释放播放页电源请求", it)
        }
    }

    override fun close() {
        val current = synchronized(this) {
            if (closed) return
            closed = true
            observer
        }
        current?.let(::detach)
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法移除播放页常亮 Hook", it)
        }
    }
}

// Observe the host sheet, including when another plugin supplies the page content.
internal fun playerSheetSite(): Site = with(DesktopUi(WorkshopApi::class.java)) {
    val player = marked("surface.PlayerBottomSheet")
    val scaffold = player.calls().single {
        it.owner().asInternalName() == "com/moriafly/salt/ui/BottomSheetScaffoldKt" &&
            it.name().stringValue().startsWith("BottomSheetScaffold-")
    }.target()
    check(scaffold.parameterTypes.getOrNull(2) == BottomSheetState::class.java)
    Site(scaffold, player.owner().replace('/', '.'))
}
