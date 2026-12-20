@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.hook.MethodHook
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import com.xuncorp.spw.workshop.api.hook.UiHookCall

internal class CompactSidebar(private val host: SidebarBindings) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        fun replace(site: Site, body: @Composable (UiHookCall) -> Unit) {
            handles += registrar.replaceComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50, body
            )
        }
        try {
            replace(host.provider) { SidebarPane(it.arguments) }
            replace(host.content) { Content(it.arguments) }
            val hover = host.captionHover
            handles += registrar.hookMethod(hover.declaringClass.name, hover.name,
                hover.parameterTypes.map { it.name }, object : MethodHook(50) {
                    override fun after(call: MethodHookParam) {
                        val original = call.result as? Modifier ?: return
                        call.setResult(captionModifier(original))
                    }
                })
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
        val navigation = host.navigation.current
        val inherited = host.pushWidth.current
        // SPW's gesture width controls the overlay position independently of its hover animation.
        // Keep the host's own expanded flag, including the title button and persisted preference.
        val width = if (active && inherited == null) {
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

    // Place the offset before SPW's hover and click handlers so the hit target moves with the icon.
    internal fun captionModifier(original: Modifier): Modifier = Modifier.composed {
        val collapsed = active && !host.isExpanded(host.navigation.current)
        val shift by animateDpAsState(if (collapsed) 16.dp else 0.dp, tween(220))
        Modifier.absoluteOffset(x = shift).then(original)
    }

    @Composable
    @Suppress("UNCHECKED_CAST")
    internal fun SidebarPane(args: List<Any?>) {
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
            // The host keeps a full-width overlay translated left. Constrain the entire native
            // subtree to its visible right edge before its fillMaxSize and lazy list are measured.
            Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopRight) {
                Box(Modifier.width(width)) {
                    CompositionLocalProvider(local provides effective, content = content)
                }
            }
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
