@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.gaboron.enhancement.ui.Site

internal class CompactSidebar(private val host: SidebarBindings) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar, provider: Site) {
        fun replace(site: Site, body: @Composable (UiHookCall) -> Unit) {
            handles += registrar.replaceComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50, body
            )
        }
        try {
            replace(provider) { SidebarPane(it.arguments) }
            replace(host.content) { Content(it.arguments) }
            replace(host.surface) { call ->
                Pane {
                    val args = call.arguments
                    host.surface.method.invoke(null, args[0], args[1], args[2], currentComposer, 0)
                }
            }
        } catch (failure: Throwable) {
            runCatching(::close).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Composable
    internal fun Pane(content: @Composable () -> Unit) {
        val inherited = host.pushWidth.current
        val pinned = active && inherited == null
        // SPW interprets a partial gesture width as a translation of the whole overlay.
        // Park that overlay closed. Only the pinned list beside NavigationContent changes width.
        CompositionLocalProvider(
            host.pushWidth provides (if (pinned) 0.dp else inherited),
            LocalPane provides if (pinned) PaneMode.HiddenOverlay else PaneMode.Original,
            content = content
        )
    }

    @Composable
    private fun Content(args: List<Any?>) {
        if (LocalPane.current != PaneMode.HiddenOverlay) {
            host.content.method.invoke(null, args[0], args[1], args[2], args[3], currentComposer, 0, 0)
            return
        }
        val bottom = host.bottomInset.invoke(host.miniPlayer.current) as Float
        PinnedNavigation(
            page = { width ->
                host.content.method.invoke(null, args[0], args[1], width.value, width.value, currentComposer, 0, 0)
            },
            sidebar = {
                // Mask 4 asks SPW for the same scoped ViewModel used by the desktop overlay.
                host.sidebar.invoke(null, Modifier.fillMaxSize(), bottom, null, currentComposer, 0, 4)
            }
        )
    }

    @Composable
    internal fun PinnedNavigation(page: @Composable (Dp) -> Unit, sidebar: @Composable () -> Unit) {
        val expanded = host.isExpanded(host.navigation.current)
        val width by animateDpAsState(if (expanded) host.expandedWidth else RailWidth, tween(220))
        page(width)
        Box(Modifier.pinnedSidebar(width, host.titleHeight)) {
            CompositionLocalProvider(
                LocalPane provides if (width <= IconRowWidth) PaneMode.Icons else PaneMode.Original,
                content = sidebar
            )
        }
    }

    @Composable
    @Suppress("UNCHECKED_CAST")
    internal fun SidebarPane(args: List<Any?>) {
        // The host still invokes Sidebar in its hidden overlay. Only compose the visible list.
        val mode = LocalPane.current
        if (mode == PaneMode.HiddenOverlay) return
        val values = args[0] as Array<ProvidedValue<*>>
        val content = args[1] as @Composable () -> Unit
        CompositionLocalProvider(*values) {
            val local = values.first().compositionLocal as ProvidableCompositionLocal<Any>
            val style = local.current
            val effective = if (mode == PaneMode.Icons) remember(style) { host.style.iconsOnly(style) } else style
            CompositionLocalProvider(local provides effective, content = content)
        }
    }

    override fun close() {
        active = false
        var failure: Throwable? = null
        for (handle in handles.asReversed()) {
            try {
                handle.close()
            } catch (error: Throwable) {
                failure?.addSuppressed(error) ?: run { failure = error }
            }
        }
        handles.clear()
        failure?.let { throw it }
    }

    private enum class PaneMode { Original, HiddenOverlay, Icons }

    private companion object {
        val LocalPane = compositionLocalOf { PaneMode.Original }
    }
}
