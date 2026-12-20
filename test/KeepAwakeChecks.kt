@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.enhancement.power

import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.unit.Density
import com.moriafly.salt.ui.BottomSheetState
import com.moriafly.salt.ui.BottomSheetValue
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinNT.HANDLE
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.runBlocking
import java.awt.Frame
import java.awt.event.HierarchyEvent
import java.awt.event.WindowEvent

fun main() {
    checkWorkshopSites(after = listOf(playerSheetSite()))
    checkPlayerWindow()
    checkPartialFailure()
    WindowsPowerRequest().close()
    println("Checked SPW player sheet, foreground transitions, disable, rollback and Windows power requests")
}

// No native peer or focus stealing. Send AWT notifications even when no new frame is rendered.
private class TestWindow : Frame() {
    var focused = false
    var visibleToUser = true
    var minimized = false
    override fun isFocused() = focused
    override fun isShowing() = visibleToUser
    override fun getExtendedState() = if (minimized) ICONIFIED else NORMAL

    fun focus(value: Boolean) {
        focused = value
        windowFocusListeners.forEach {
            if (value) it.windowGainedFocus(WindowEvent(this, WindowEvent.WINDOW_GAINED_FOCUS))
            else it.windowLostFocus(WindowEvent(this, WindowEvent.WINDOW_LOST_FOCUS))
        }
    }

    fun minimize(value: Boolean) {
        minimized = value
        windowStateListeners.forEach { it.windowStateChanged(WindowEvent(this, WindowEvent.WINDOW_STATE_CHANGED)) }
    }

    fun showWindow(value: Boolean) {
        visibleToUser = value
        val event = HierarchyEvent(this, HierarchyEvent.HIERARCHY_CHANGED, this, null, HierarchyEvent.SHOWING_CHANGED.toLong())
        hierarchyListeners.forEach { it.hierarchyChanged(event) }
    }
}

private fun checkPlayerWindow() {
    val window = TestWindow()
    var acquired = 0
    var released = 0
    val feature = PlayerKeepAwake(::error) {
        acquired++
        AutoCloseable { released++ }
    }
    fun sheet(value: BottomSheetValue) = BottomSheetState(value, Density(1f), tween(220)) { true }
    val collapsed = sheet(BottomSheetValue.Collapsed)
    val expanded = sheet(BottomSheetValue.Expanded)
    var current by mutableStateOf(collapsed)
    val scene = ImageComposeScene(8, 8, Density(1f)) {
        CompositionLocalProvider(LocalAwtWindow provides window) { feature.Observe(current) }
    }
    fun render(state: BottomSheetState) {
        current = state
        scene.render().close()
    }
    try {
        render(collapsed)
        window.focus(true)
        check(acquired == 0)
        window.focus(false)
        render(expanded)
        check(acquired == 0)
        window.focus(true)
        window.focus(true)
        render(expanded)
        check(acquired == 1 && released == 0)
        window.focus(false)
        check(released == 1)
        window.focus(true)
        window.minimize(true)
        check(acquired == 2 && released == 2)
        window.minimize(false)
        window.showWindow(false)
        check(acquired == 3 && released == 3)
        window.showWindow(true)
        // SPW collapses the same sheet instance. No focus event or window replacement.
        runBlocking { expanded.collapse() }
        scene.render().close()
        check(acquired == 4 && released == 4)
        render(sheet(BottomSheetValue.Expanded))
        val stale = window.windowFocusListeners.single()
        feature.close()
        check(acquired == 5 && released == 5)
        check(window.windowFocusListeners.isEmpty() && window.windowStateListeners.isEmpty() && window.hierarchyListeners.isEmpty())
        stale.windowGainedFocus(WindowEvent(window, WindowEvent.WINDOW_GAINED_FOCUS))
        render(collapsed)
        render(sheet(BottomSheetValue.Expanded))
        check(acquired == 5 && released == 5)
    } finally {
        scene.close()
        feature.close()
        window.dispose()
    }
}

private fun checkPartialFailure() {
    val calls = mutableListOf<String>()
    val api = object : PowerApi {
        override fun PowerCreateRequest(context: ReasonContext) = HANDLE(Pointer.createConstant(1L))
        override fun PowerSetRequest(handle: HANDLE, type: Int): Boolean {
            calls += "set $type"
            return type != 0
        }
        override fun PowerClearRequest(handle: HANDLE, type: Int) = calls.add("clear $type")
        override fun CloseHandle(handle: HANDLE) = calls.add("close")
    }
    check(runCatching { WindowsPowerRequest(api) }.isFailure)
    check(calls == listOf("set 1", "set 0", "clear 1", "close")) { calls }
}
