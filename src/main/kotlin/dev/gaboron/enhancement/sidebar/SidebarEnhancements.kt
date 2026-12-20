@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi

internal class SidebarEnhancements(private val registrar: HookRegistrar) : AutoCloseable {
    private var compact: CompactSidebar? = null
    private var icons: SidebarIcons? = null

    fun configure(pin: Boolean, lineIcons: Boolean, starting: Boolean) {
        if (!lineIcons) removeIcons()
        if (!pin || compact?.isClosed == true) removeCompact()
        if (pin == (compact != null) && lineIcons == (icons != null)) return
        val ui = DesktopUi(WorkshopApi::class.java)
        if (pin && compact == null) {
            compact = CompactSidebar(SidebarBindings.resolve(ui)).also { it.install(registrar, starting) }
        }
        if (lineIcons && icons == null) {
            icons = SidebarIcons(ui.iconSpacer()).also { it.install(registrar) }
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

    override fun close() {
        try {
            removeIcons()
        } finally {
            removeCompact()
        }
    }
}
