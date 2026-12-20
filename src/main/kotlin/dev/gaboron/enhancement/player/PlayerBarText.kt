@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.runtime.InternalComposeApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class PlayerBarText : AutoCloseable {
    private val nodes = PlayerBarNodes()
    private var hook: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        val site = playerBarMenu(WorkshopApi::class.java)
        hook = registrar.afterComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { Decorate() }
    }

    @Composable
    fun Decorate() {
        if (!active) return
        val scope = rememberCoroutineScope()
        val labels = remember { TrackLabels(nodes, scope) }
        // The native menu and the optional right-gap replacement both end in the bar's Row.
        // Wait for the cover and its children to be attached before reading their modifiers.
        currentComposer.apply<TrackLabels, Any>(labels) { it.row = this as? LayoutInfo }
        SideEffect { labels.attach() }
        DisposableEffect(labels) { onDispose { labels.close() } }
    }

    override fun close() {
        active = false
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除播放条文字 Hook", it)
        }
    }
}

private class TrackLabels(private val nodes: PlayerBarNodes, scope: CoroutineScope) {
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
    private val marquee = watch.basicMarquee(
        iterations = Int.MAX_VALUE,
        initialDelayMillis = 1200,
        repeatDelayMillis = 1200
    )

    fun attach(): Unit = with(nodes) {
        val cover = row?.takeIf { it.isAttached }?.childrenInfo?.firstOrNull() ?: return
        val info = cover.childrenInfo.lastOrNull() ?: return
        if (info.modifier != Modifier.fillMaxWidth() && !column.owns(info)) return
        column.applyTo(info, Modifier.onGloballyPositioned { update(cover, info) })
        update(cover, info)
    }

    private fun update(cover: LayoutInfo, info: LayoutInfo) = with(nodes) {
        // The collapsed cover reserves space for artwork before the text column.
        // The expanded player has a seek bar instead of an artist.
        val labels = if (cover.childrenInfo.size == 2) info.findLabels() else null
        title.applyTo(labels?.first(), marquee)
        val secondary = labels?.last()?.childrenInfo?.lastOrNull()?.childrenInfo?.singleOrNull()
        artist.applyTo(secondary, if (secondary?.hasText == true) marquee else watch)
    }

    fun close() {
        row = null
        column.restore()
        title.restore()
        artist.restore()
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
