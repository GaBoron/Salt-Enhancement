@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.*
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi

/** Both options share one sidebar style provider. Only compact mode changes the main window layout. */
internal class SidebarEnhancements(private val registrar: HookRegistrar) : AutoCloseable {
    private var provider: AutoCloseable? = null
    private var compact by mutableStateOf<CompactSidebar?>(null)
    private var icons by mutableStateOf<SidebarIcons?>(null)

    fun configure(pin: Boolean, lineIcons: Boolean) {
        if (!pin && !lineIcons) return close()
        if (!lineIcons) removeIcons()
        if (!pin) removeCompact()
        if (pin == (compact != null) && lineIcons == (icons != null)) return
        val ui = DesktopUi(WorkshopApi::class.java)
        if (provider == null) {
            val site = ui.sidebarProvider()
            provider = registrar.replaceComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
            ) { SidebarPane(it.arguments, compact, icons) }
        }
        try {
            if (pin && compact == null) {
                compact = CompactSidebar(SidebarBindings.resolve(ui)).also { it.install(registrar) }
            }
            if (lineIcons && icons == null) {
                icons = SidebarIcons(IconBindings.resolve(ui)).also { it.install(registrar) }
            }
        } finally {
            if (compact == null && icons == null) close()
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
        removeIcons()
        try {
            removeCompact()
        } finally {
            val previous = provider
            provider = null
            previous?.close()
        }
    }
}

@Composable
@Suppress("UNCHECKED_CAST")
internal fun SidebarPane(args: List<Any?>, compact: CompactSidebar?, icons: SidebarIcons?) {
    // The host still invokes Sidebar in its hidden overlay. Only compose the visible list.
    val mode = CompactSidebar.LocalPane.current
    if (mode == CompactSidebar.PaneMode.HiddenOverlay) return
    val values = args[0] as Array<ProvidedValue<*>>
    val content = args[1] as @Composable () -> Unit
    CompositionLocalProvider(*values) {
        val local = values.first().compositionLocal as ProvidableCompositionLocal<Any>
        val style = local.current
        val compactStyle = compact?.style
        val effective = if (mode == CompactSidebar.PaneMode.Icons && compactStyle != null) {
            remember(style, compactStyle) { compactStyle.iconsOnly(style) }
        } else style
        CompositionLocalProvider(
            local provides effective,
            LocalSidebarIcons provides icons?.style(effective),
            content = content
        )
    }
}
