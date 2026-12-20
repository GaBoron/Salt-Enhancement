@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.runtime.InternalComposeApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site

internal fun DesktopUi.iconSpacer(): Site {
    val layout = marked("sidebar.SidebarItemLayout")
    val spacer = layout.calls().single {
        it.owner().asInternalName() == "androidx/compose/foundation/layout/SpacerKt" &&
            it.name().equalsString("Spacer")
    }.target()
    return Site(spacer, layout.owner().replace('/', '.'))
}

internal class SidebarIcons(private val spacer: Site) : AutoCloseable {
    private val nodes = IconNodes()
    private var handle: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        // The spacer follows the icon in SidebarItemLayout, including rows created
        // reflectively by plugins. Workshop does not propagate method return edits.
        handle = registrar.afterComposable(
            spacer.method.declaringClass.name, spacer.method.name, spacer.caller, spacer.parameters, 50
        ) { DecorateIcon() }
    }

    @Composable
    fun DecorateIcon() {
        if (!active) return
        val color = SaltTheme.colors.text
        val density = LocalDensity.current.density
        val effect = remember(color, density) {
            runCatching { lineIconEffect(color, density) }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法绘制线条图标，保留原图标", it)
            }.getOrNull()
        } ?: return
        val layer = remember { IconLayer(nodes) }
        // During insertion the applier hasn't attached the row yet. Wait until
        // Compose has committed its children and materialized their modifiers.
        currentComposer.apply<IconLayer, Any>(layer) { it.row = this }
        SideEffect { layer.update(effect) }
        DisposableEffect(layer) { onDispose { layer.restore() } }
    }

    override fun close() {
        active = false
        handle?.close()
        handle = null
    }
}

private class IconNodes {
    private val node = Modifier::class.java.classLoader.loadClass("androidx.compose.ui.node.LayoutNode")
    private val children = node.getMethod("getChildrenInfo")
    private val attached = node.getMethod("isAttached")
    private val deactivated = node.getMethod("isDeactivated")
    private val read = node.getMethod("getModifier")
    private val write = node.getMethod("setModifier", Modifier::class.java)

    // Desktop route rows have horizontal insets only. Playlist rows add vertical
    // padding and use the same 28 dp box for artwork, so size alone is ambiguous.
    private val navigationPadding = Modifier.padding(horizontal = 6.dp)
    val iconSize = Modifier.size(28.dp)

    fun icon(row: Any): Any? {
        if (!node.isInstance(row) || !available(row)) return null
        if (!modifier(row).any { it == navigationPadding }) return null
        return (children.invoke(row) as List<*>).firstOrNull()?.takeIf { available(it) }
    }

    fun available(item: Any) = attached.invoke(item) == true && deactivated.invoke(item) == false
    fun modifier(item: Any) = read.invoke(item) as Modifier
    fun set(item: Any, modifier: Modifier) {
        write.invoke(item, modifier)
    }
}

private class IconLayer(private val nodes: IconNodes) {
    private class Applied(val target: Any, val original: Modifier, val decorated: Modifier, val effect: RenderEffect)

    var row: Any? = null
    private var applied: Applied? = null

    fun update(effect: RenderEffect) {
        val icon = row?.let(nodes::icon)
        val current = applied
        if (current != null && current.target === icon && current.effect === effect &&
            nodes.modifier(current.target) === current.decorated
        ) return
        restore()
        if (icon == null) return
        val modifier = nodes.modifier(icon)
        if (modifier != nodes.iconSize) return
        val decorated = modifier.graphicsLayer { renderEffect = effect }
        nodes.set(icon, decorated)
        applied = Applied(icon, modifier, decorated, effect)
    }

    fun restore() {
        val previous = applied ?: return
        applied = null
        // Recomposition or lazy-list reuse can already have replaced this node's modifier.
        if (nodes.available(previous.target) && nodes.modifier(previous.target) === previous.decorated) {
            nodes.set(previous.target, previous.original)
        }
    }
}
