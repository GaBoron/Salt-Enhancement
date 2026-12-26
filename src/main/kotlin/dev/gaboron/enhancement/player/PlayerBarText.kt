@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.runtime.InternalComposeApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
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

internal fun Modifier.playerBarMarquee(): Modifier =
    basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200, repeatDelayMillis = 1200)

internal class PlayerBarText(
    initial: PlayerBarTextMode,
    private val documents: () -> StateFlow<*> = { PlayerLyrics.content() }
) : AutoCloseable {
    private val nodes = PlayerBarNodes()
    private var hook: AutoCloseable? = null
    var mode by mutableStateOf(initial)
    var showLyrics by mutableStateOf(false)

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
        if (current == PlayerBarTextMode.Native && !showLyrics) return
        val scope = rememberCoroutineScope()
        val expansion = if (current == PlayerBarTextMode.Expand) {
            remember(controlsAlpha) { TextExpansion(controlsAlpha) }
        } else null
        if (expansion != null) {
            val hidden = expansion.hidden
            LaunchedEffect(expansion, hidden) {
                if (hidden) expansion.progress.animateTo(1f, tween(320))
                else expansion.progress.snapTo(0f)
            }
        }
        val motion = if (showLyrics) {
            val layer = rememberGraphicsLayer()
            remember(current, expansion, layer) { BarLyricMotion(scope, layer) }
        } else null
        val labels = remember(current, expansion, motion) {
            TrackLabels(nodes, scope, expansion, current == PlayerBarTextMode.Marquee, motion)
        }
        val lyric = if (showLyrics && labels.collapsed) currentBarLyric(documents) else null
        // The native menu and the optional right-gap replacement both end in the bar's Row.
        // Wait for the cover and its children to be attached before reading their modifiers.
        currentComposer.apply<TrackLabels, Any>(labels) { it.row = this as? LayoutInfo }
        SideEffect { labels.attach(lyric) }
        DisposableEffect(labels) { onDispose { labels.close() } }
    }

    override fun close() {
        showLyrics = false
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
    private val expansion: TextExpansion?,
    private val marquee: Boolean,
    private val motion: BarLyricMotion?
) {
    private val watch = WatchReplacement {
        scope.launch {
            // SPW may still be replacing the modifier chain during onDetach.
            withFrameNanos { }
            attach()
        }
    }
    var row: LayoutInfo? = null
    var collapsed by mutableStateOf(false)
        private set
    private var lyric: BarLyric? = null
    private val column = Decoration(nodes)
    private val title = Decoration(nodes)
    private val artist = Decoration(nodes)
    private val hints = Decoration(nodes)
    private val marqueeDisplay = if (marquee) watch.playerBarMarquee() else watch
    private fun display(line: Decoration) = if (expansion != null) watch.expandText(expansion, line) else marqueeDisplay
    private val titleDisplay = if (motion == null) display(title) else {
        motion.wrap(display(title)) {
            if (expansion?.hidden == true) expansion.available else column.width
        }
    }
    private val artistDisplay = display(artist)

    fun attach(current: BarLyric? = lyric): Unit = with(nodes) {
        if (current != lyric) motion?.change(lyric, current)
        lyric = current
        val bar = row?.takeIf { it.isAttached } ?: return
        val cover = bar.childrenInfo.firstOrNull() ?: return
        val info = cover.childrenInfo.lastOrNull() ?: return
        if (info.modifier != Modifier.fillMaxWidth() && !column.owns(info)) return
        column.applyTo(info, Modifier.onGloballyPositioned { coordinates ->
            // Measure relative to this bar, including its actual artwork and capsule insets.
            if (expansion != null) {
                val start = bar.coordinates.localPositionOf(coordinates, Offset.Zero).x.roundToInt()
                val inset = with(bar.density) { 20.dp.roundToPx() }
                expansion.compactWidth = coordinates.size.width
                expansion.available = bar.width - start - inset
            }
            update(cover, info)
        })
        update(cover, info)
    }

    private fun update(cover: LayoutInfo, info: LayoutInfo) = with(nodes) {
        val isCollapsed = cover.childrenInfo.size == 2
        val labels = if (isCollapsed || marquee) info.findLabels() else null
        collapsed = isCollapsed && labels != null
        val useLyric = collapsed && lyric != null
        title.applyTo(
            labels?.first(),
            if (isCollapsed) titleDisplay else marqueeDisplay,
            if (useLyric) lyric?.text else null
        )

        // AnimatedContent keeps both slots while the pointer hints enter or exit.
        // Only a direct text child is an artist. Never descend into the hint row.
        val slots = if (isCollapsed) labels.orEmpty().drop(2).flatMap { it.childrenInfo } else emptyList()
        val children = slots.flatMap { it.childrenInfo }
        val secondary = children.firstOrNull { it.hasText }
        artist.applyTo(secondary, artistDisplay, if (useLyric) lyric?.timeline?.subtitle else null)
        hints.applyTo(children.firstOrNull { !it.hasText }, watch)
    }

    fun close() {
        motion?.clear()
        row = null
        column.restore()
        title.restore()
        artist.restore()
        hints.restore()
    }
}

// SPW's animated alpha includes its auto-hide setting, pointer delay and open menus.
// Both lines share a clock, but each reveals only as far as its own text extends.
private class TextExpansion(controlsAlpha: () -> Float) {
    val hidden by derivedStateOf(structuralEqualityPolicy()) { controlsAlpha() == 0f }
    val progress = Animatable(0f)
    var compactWidth by mutableIntStateOf(0)
    var available by mutableIntStateOf(0)
}

// Keep the native hit targets and measure once. Read progress only while drawing.
private fun Modifier.expandText(expansion: TextExpansion, label: Decoration): Modifier {
    var compactEnd: Float? = null
    return onGloballyPositioned {
        // SPW may break before the last word, leaving a gap inside the original width.
        if (!expansion.hidden) compactEnd = label.lineEnd()
    }.layout { measurable, constraints ->
        val expand = expansion.hidden && expansion.available > constraints.maxWidth
        val line = measurable.measure(if (expand) constraints.copy(maxWidth = Constraints.Infinity) else constraints)
        layout(constraints.constrainWidth(line.width), line.height) { line.place(0, 0) }
    }.drawWithContent {
        val compact = expansion.compactWidth.toFloat()
        val end = minOf(size.width, expansion.available.toFloat())
        if (end <= compact || !expansion.hidden) {
            drawContent()
            return@drawWithContent
        }
        val start = minOf(compactEnd ?: compact, compact)
        val progress = expansion.progress.value
        clipRect(right = lerp(start, end, progress)) {
            val zoom = lerp(1f, end / size.width, progress)
            scale(zoom, Offset(0f, center.y)) { this@drawWithContent.drawContent() }
        }
    }
}

internal class PlayerBarNodes {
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
    val LayoutInfo.config get() = semantics.invoke(this) as? SemanticsConfiguration
    val LayoutInfo.hasText get() = config?.getOrNull(SemanticsProperties.Text) != null

    // Walk through AnimatedContent wrappers only while there is a single layout.
    fun LayoutInfo.findLabels(): List<LayoutInfo>? {
        val items = childrenInfo
        if (items.size >= 3 && items.first().hasText && items[1].modifier == Modifier.height(2.dp)) return items
        return items.singleOrNull()?.findLabels()
    }
}

// Hover replaces the artist with a row of hints, then creates a new text node.
// The column need not move, so watch the outgoing content as well as its bounds.
internal data class WatchReplacement(val callback: () -> Unit) : ModifierNodeElement<WatchReplacement.Node>() {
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
    private val substitution = BarTextSubstitution()
    val width get() = target?.width ?: 0

    fun owns(node: LayoutInfo) = target === node && with(nodes) { node.modifier === applied }

    fun lineEnd(): Float? = with(nodes) {
        // GetTextLayoutResult describes the original label even during substitution.
        if (substitution.active) return null
        val read = target?.config?.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val results = mutableListOf<TextLayoutResult>()
        if (read(results)) results.firstOrNull()?.getLineRight(0) else null
    }

    fun applyTo(node: LayoutInfo?, extra: Modifier, text: String? = null): Unit = with(nodes) {
        if (node == null) return restore()
        if (!owns(node)) {
            restore()
            original = node.modifier
            applied = extra.then(original)
            target = node
            node.modifier = applied
        }
        if (text != null || substitution.active) substitution.show(node.config, text)
    }

    fun restore(): Unit = with(nodes) {
        val previous = target ?: return
        if (previous.isAttached && !previous.isDeactivated) {
            if (substitution.active) substitution.show(previous.config, null)
            if (owns(previous)) previous.modifier = original
        }
        substitution.forget()
        target = null
        original = Modifier
        applied = Modifier
    }
}
