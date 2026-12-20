@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.hook.UiHookCall

internal class CompactSidebar(private val host: SidebarBindings) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(false)

    fun install(registrar: HookRegistrar) {
        fun replace(site: Site, body: @Composable (UiHookCall) -> Unit) {
            handles += registrar.replaceComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50, body
            )
        }
        try {
            replace(host.provider) { ProvideStyle(it.arguments) }
            replace(host.sidebar) { Sidebar(it.arguments) }
            replace(host.content) { Content(it.arguments) }
            replace(host.surface) { call ->
                Pane(active) {
                    val args = call.arguments
                    host.surface.method.invoke(null, args[0], args[1], args[2], currentComposer, 0)
                }
            }
            active = true
        } catch (failure: Throwable) {
            runCatching(::close).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    @Composable
    internal fun Pane(enabled: Boolean, content: @Composable () -> Unit) {
        val navigation = host.navigation.current
        val inherited = host.pushWidth.current
        // SPW's gesture width controls the overlay position independently of its hover animation.
        // Keep the host's own expanded flag, including the title button and persisted preference.
        val width = if (enabled && inherited == null) {
            val expanded = host.isExpanded(navigation)
            val animated by animateDpAsState(if (expanded) host.expandedWidth else RailWidth, tween(220))
            animated
        } else null
        CompositionLocalProvider(host.pushWidth provides (width ?: inherited), LocalWidth provides width, content = content)
    }

    @Composable
    private fun Content(args: List<Any?>) {
        // Gesture mode reserves no space by default. Match the inset to the actual overlay edge.
        val inset = LocalWidth.current?.value ?: args[2]
        host.content.method.invoke(null, args[0], args[1], inset, args[3], currentComposer, 0, 0)
    }

    @Composable
    private fun Sidebar(args: List<Any?>) {
        val modifier = args[0] as Modifier
        val width = LocalWidth.current
        val visible = if (width == null) modifier else modifier.visiblePane(width)
        // The last parameter is the default mask for SPW's own ViewModel.
        host.sidebar.method.invoke(null, visible, args[1], args[2], currentComposer, 0, 4)
    }

    @Composable
    @Suppress("UNCHECKED_CAST")
    internal fun ProvideStyle(args: List<Any?>) {
        val values = args[0] as Array<ProvidedValue<*>>
        val content = args[1] as @Composable () -> Unit
        CompositionLocalProvider(*values) {
            val width = LocalWidth.current ?: host.expandedWidth
            val local = values.first().compositionLocal as ProvidableCompositionLocal<Any>
            val style = local.current
            val effective = remember(width, style) {
                if (width < host.expandedWidth && host.style.type.isInstance(style)) {
                    host.style.apply(style, (width - RailWidth) / (host.expandedWidth - RailWidth))
                } else style
            }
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

    private companion object {
        val LocalWidth = compositionLocalOf<Dp?> { null }
    }
}

// The overlay slides left in a full-width container. Its visible portion is the right edge.
internal fun Modifier.visiblePane(width: Dp) = wrapContentWidth(AbsoluteAlignment.Right).width(width)
