@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.runtime.InternalComposeApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal enum class PlayerBarTextMode {
    Native, Marquee, Expand;

    companion object {
        fun select(marquee: Boolean, expand: Boolean) = when {
            expand -> Expand
            marquee -> Marquee
            else -> Native
        }
    }
}

internal class PlayerBarText(initial: PlayerBarTextMode) : AutoCloseable {
    private val nodes = PlayerBarNodes()
    private var hook: AutoCloseable? = null
    var mode by mutableStateOf(initial)

    @Suppress("UNCHECKED_CAST")
    fun install(registrar: HookRegistrar) {
        val site = playerBarMenu(WorkshopApi::class.java)
        hook = registrar.afterComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { Decorate(it.arguments[0] as () -> Float) }
    }

    @Composable
    fun Decorate(controlsAlpha: () -> Float) {
        val current = mode
        if (current == PlayerBarTextMode.Native) return
        val scope = rememberCoroutineScope()
        val alpha = if (current == PlayerBarTextMode.Expand) controlsAlpha else null
        val labels = remember(alpha) { TrackLabels(nodes, scope, alpha) }
        // The native menu and the optional right-gap replacement both end in the bar's Row.
        // Wait for the cover and its children to be attached before reading their modifiers.
        currentComposer.apply<TrackLabels, Any>(labels) { it.row = this as? LayoutInfo }
        SideEffect { labels.attach() }
        DisposableEffect(labels) { onDispose { labels.close() } }
    }

    override fun close() {
        mode = PlayerBarTextMode.Native
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除播放条文字 Hook", it)
        }
    }
}

private class TrackLabels(
    private val nodes: PlayerBarNodes,
    scope: CoroutineScope,
    controlsAlpha: (() -> Float)?
) {
    private val watch = WatchReplacement {
        scope.launch {
            // SPW may still be replacing the modifier chain during onDetach.
            withFrameNanos { }
            attach()
        }
    }
    var row: LayoutInfo? = null
    private val column = Decoration(nodes)
    private val title = Decoration(nodes)
    private val artist = Decoration(nodes)
    private var available by mutableIntStateOf(0)
    private val display = if (controlsAlpha == null) {
        watch.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200, repeatDelayMillis = 1200)
    } else {
        // SPW supplies the same animated alpha to the center buttons and the menu.
        // It includes the auto-hide setting, pointer delay and open popup state.
        val hidden by derivedStateOf(structuralEqualityPolicy()) { controlsAlpha() == 0f }
        watch.expandText { if (hidden) available else 0 }
    }

    fun attach(): Unit = with(nodes) {
        val bar = row?.takeIf { it.isAttached } ?: return
        val cover = bar.childrenInfo.firstOrNull() ?: return
        val info = cover.childrenInfo.lastOrNull() ?: return
        if (info.modifier != Modifier.fillMaxWidth() && !column.owns(info)) return
        column.applyTo(info, Modifier.onGloballyPositioned { coordinates ->
            // Measure relative to this bar, including its actual artwork and capsule insets.
            val start = bar.coordinates.localPositionOf(coordinates, Offset.Zero).x.roundToInt()
            val inset = with(bar.density) { 20.dp.roundToPx() }
            available = bar.width - start - inset
            update(cover, info)
        })
        update(cover, info)
    }

    private fun update(cover: LayoutInfo, info: LayoutInfo) = with(nodes) {
        // The collapsed cover reserves space for artwork before the text column.
        // The expanded player has a seek bar instead of an artist.
        val labels = if (cover.childrenInfo.size == 2) info.findLabels() else null
        title.applyTo(labels?.first(), display)

        // Each AnimatedContent slot wraps either the artist or the row of mouse hints.
        val slot = labels?.last()?.childrenInfo?.lastOrNull()
        val secondary = slot?.childrenInfo?.singleOrNull()
        artist.applyTo(secondary, if (secondary?.hasText == true) display else watch)
    }

    fun close() {
        row = null
        column.restore()
        title.restore()
        artist.restore()
    }
}

// Keep the native layout and hit targets. Only the drawing can extend into the
// controls' space. Scale a line down only when even the whole bar cannot fit it.
private fun Modifier.expandText(availableWidth: () -> Int) = layout { measurable, constraints ->
    val expand = availableWidth() > constraints.maxWidth
    val line = measurable.measure(if (expand) constraints.copy(maxWidth = Constraints.Infinity) else constraints)
    layout(constraints.constrainWidth(line.width), line.height) { line.place(0, 0) }
}.drawWithContent {
    val width = availableWidth()
    if (width > 0 && width < size.width) {
        scale(width / size.width, Offset(0f, center.y)) { this@drawWithContent.drawContent() }
    } else {
        drawContent()
    }
}

private class PlayerBarNodes {
    private val type = Modifier::class.java.classLoader.loadClass("androidx.compose.ui.node.LayoutNode")
    private val children = type.getMethod("getChildrenInfo")
    private val semantics = type.getMethod("getSemanticsConfiguration")
    private val read = type.getMethod("getModifier")
    private val write = type.getMethod("setModifier", Modifier::class.java)

    @Suppress("UNCHECKED_CAST")
    val LayoutInfo.childrenInfo get() = children.invoke(this) as List<LayoutInfo>
    var LayoutInfo.modifier: Modifier
        get() = read.invoke(this) as Modifier
        set(value) { write.invoke(this, value) }
    val LayoutInfo.hasText get() =
        (semantics.invoke(this) as? SemanticsConfiguration)?.getOrNull(SemanticsProperties.Text) != null

    // Walk through AnimatedContent wrappers only while there is a single layout.
    fun LayoutInfo.findLabels(): List<LayoutInfo>? {
        val items = childrenInfo
        if (items.size == 3 && items.first().hasText && items[1].modifier == Modifier.height(2.dp)) return items
        return items.singleOrNull()?.findLabels()
    }
}

// Hover replaces the artist with a row of hints, then creates a new text node.
// The column need not move, so watch the outgoing content as well as its bounds.
private data class WatchReplacement(val callback: () -> Unit) : ModifierNodeElement<WatchReplacement.Node>() {
    override fun create() = Node(callback)
    override fun update(node: Node) { node.callback = callback }

    class Node(var callback: () -> Unit) : Modifier.Node() {
        override fun onDetach() = callback()
    }
}

// Restore only our own changes. Recomposition can already have replaced a text modifier.
private class Decoration(private val nodes: PlayerBarNodes) {
    private var target: LayoutInfo? = null
    private var original: Modifier = Modifier
    private var applied: Modifier = Modifier

    fun owns(node: LayoutInfo) = target === node && with(nodes) { node.modifier === applied }

    fun applyTo(node: LayoutInfo?, extra: Modifier): Unit = with(nodes) {
        if (node != null && owns(node)) return
        restore()
        if (node == null) return
        original = node.modifier
        applied = extra.then(original)
        target = node
        node.modifier = applied
    }

    fun restore(): Unit = with(nodes) {
        val previous = target ?: return
        if (previous.isAttached && !previous.isDeactivated && owns(previous)) {
            previous.modifier = original
        }
        target = null
        original = Modifier
        applied = Modifier
    }
}
