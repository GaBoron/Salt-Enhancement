@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.runtime.InternalComposeApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.gaboron.enhancement.ui.Site

internal class CompactSidebar(
    private val host: SidebarBindings,
    private val onInstalled: () -> Unit = {}
) : AutoCloseable {
    private enum class Phase { Pending, Installed, Closed }

    private val handles = mutableListOf<AutoCloseable>()
    private var startupObserver: AutoCloseable? = null
    private var phase by mutableStateOf(Phase.Pending)
    val isClosed get() = phase == Phase.Closed
    val isInstalled get() = phase == Phase.Installed

    private fun HookRegistrar.replace(site: Site, body: @Composable (UiHookCall) -> Unit) {
        handles += replaceComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50, body
        )
    }

    @Synchronized
    fun install(registrar: HookRegistrar, starting: Boolean) {
        if (!starting) {
            installLayout(registrar)
            return
        }

        // SPW calls start() inside the enable sheet. The desktop background is a sibling
        // of the navigation content and renders even when the sidebar is hidden.
        val site = host.background
        startupObserver = registrar.afterComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) {
            if (phase == Phase.Pending && !host.isEnablingPlugin()) {
                LaunchedEffect(this) { finishStartup(registrar) }
            }
        }
    }

    @Synchronized
    private fun finishStartup(registrar: HookRegistrar) {
        if (phase != Phase.Pending) return
        try {
            installLayout(registrar)
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is LinkageError) throw failure
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法启用紧凑侧栏", failure)
            WorkshopApi.ui.toast(
                "无法启用紧凑侧栏，请检查插件与当前 SPW 版本是否兼容。",
                WorkshopApi.Ui.ToastType.Warning
            )
        }
    }

    private fun installLayout(registrar: HookRegistrar) {
        try {
            registrar.replace(host.provider) { SidebarPane(it.arguments) }
            registrar.replace(host.content) { Content(it.arguments) }
            registrar.replace(host.surface) { call ->
                Pane {
                    val args = call.arguments
                    host.surface.method.invoke(null, args[0], args[1], args[2], currentComposer, 0)
                }
            }
            onInstalled()
            phase = Phase.Installed
            startupObserver?.close()
            startupObserver = null
        } catch (failure: Throwable) {
            runCatching(::close).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Composable
    internal fun Pane(content: @Composable () -> Unit) {
        val inherited = host.pushWidth.current
        val pinned = phase != Phase.Closed && inherited == null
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

    @Composable
    internal fun DecorateLabel(nodes: SidebarRowNodes) {
        val hidden = phase != Phase.Closed && LocalPane.current == PaneMode.Icons
        val slot = remember { LabelSlot(nodes) }
        currentComposer.apply<LabelSlot, Any>(slot) { it.row = this }
        SideEffect { slot.update(hidden) }
        DisposableEffect(slot) { onDispose { slot.restore() } }
    }

    @Synchronized
    override fun close() {
        phase = Phase.Closed
        startupObserver?.let(handles::add)
        startupObserver = null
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

    private class LabelSlot(private val nodes: SidebarRowNodes) {
        private class Applied(val target: Any, val original: Modifier, val hidden: Modifier)

        var row: Any? = null
        private var applied: Applied? = null

        fun update(hidden: Boolean) {
            if (!hidden) {
                restore()
                return
            }
            val target = row?.let(nodes::label)
            val current = applied
            if (current != null && current.target === target && nodes.modifier(current.target) === current.hidden) return
            restore()
            if (target == null) return
            val original = nodes.modifier(target)
            // Keep weight/parent data intact for Compose while collapsing and unplacing the text
            // so even multi-line playlist labels cannot paint glyphs or expand compact row height.
            val collapsed = HiddenTextLayout.then(original)
            nodes.set(target, collapsed)
            applied = Applied(target, original, collapsed)
        }

        fun restore() {
            val previous = applied ?: return
            applied = null
            if (nodes.available(previous.target) && nodes.modifier(previous.target) === previous.hidden) {
                nodes.set(previous.target, previous.original)
            }
        }
    }

    private enum class PaneMode { Original, HiddenOverlay, Icons }

    private companion object {
        val LocalPane = staticCompositionLocalOf { PaneMode.Original }
        val HiddenTextLayout = Modifier.layout { measurable, _ ->
            measurable.measure(Constraints.fixed(0, 0))
            layout(0, 0) {}
        }
    }
}
