@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site

internal class SidebarEnhancements(private val registrar: HookRegistrar) : AutoCloseable {
    private val rowNodes by lazy { SidebarRowNodes() }
    private val spacerLock = Any()
    private var compact by mutableStateOf<CompactSidebar?>(null)
    private var icons by mutableStateOf<SidebarIcons?>(null)
    private var spacerHandle: AutoCloseable? = null
    private var spacerSite: Site? = null

    fun configure(pin: Boolean, lineIcons: Boolean, starting: Boolean) {
        if (!lineIcons) removeIcons()
        if (!pin || compact?.isClosed == true) removeCompact()
        if (!pin && !lineIcons) {
            removeSpacer()
            return
        }
        val currentSpacer = synchronized(spacerLock) { spacerHandle }
        if (pin == (compact != null) && lineIcons == (icons != null) &&
            (!lineIcons && compact?.isInstalled != true || currentSpacer != null)
        ) return
        val ui = DesktopUi(WorkshopApi::class.java)
        spacerSite = ui.iconSpacer()
        if (lineIcons && icons == null) {
            ensureSpacer()
            icons = SidebarIcons(rowNodes)
        }
        if (pin && compact == null) {
            compact = CompactSidebar(SidebarBindings.resolve(ui, RailWidth.value), ::ensureSpacer).also {
                it.install(registrar, starting)
            }
        }
        if (icons == null && compact?.isInstalled != true) {
            removeSpacer()
        }
    }

    private fun ensureSpacer() {
        synchronized(spacerLock) {
            if (spacerHandle != null) return
            val spacer = checkNotNull(spacerSite)
            // The spacer follows the icon in SidebarItemLayout, including rows created
            // reflectively by plugins. Workshop does not propagate method return edits.
            spacerHandle = registrar.afterComposable(
                spacer.method.declaringClass.name, spacer.method.name, spacer.caller, spacer.parameters, 50
            ) {
                compact?.DecorateLabel(rowNodes)
                icons?.DecorateIcon()
            }
        }
    }

    private fun removeIcons() {
        val previous = icons
        icons = null
        previous?.close()
    }

    private fun removeCompact() {
        val previous = compact
        compact = null
        previous?.close()
    }

    private fun removeSpacer() {
        val previous = synchronized(spacerLock) {
            spacerHandle.also { spacerHandle = null }
        }
        previous?.close()
    }

    override fun close() {
        try {
            removeIcons()
        } finally {
            try {
                removeCompact()
            } finally {
                removeSpacer()
            }
        }
    }
}
