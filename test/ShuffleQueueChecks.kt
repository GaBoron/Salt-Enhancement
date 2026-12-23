@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import com.moriafly.salt.ui.SaltTheme
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.checkWorkshopSites

fun main() = java.awt.EventQueue.invokeAndWait {
    val popup = ShuffleQueue()
    checkWorkshopSites(popup.site)
    val registrar = TestUiRegistrar(setOf(popup.site))
    popup.install(registrar)
    check(registrar.registered.size == 1)
    val order = popup.order
    val constructor = order.state.constructors.single()
    val modes = constructor.parameterTypes.first().enumConstants.associateBy { (it as Enum<*>).name }
    fun entry(id: Int, song: String) = order.item.constructors.single().newInstance(id, song)
    val first = entry(10, "A")
    val second = entry(20, "B")
    val repeat = entry(30, "A")
    val normal = listOf(first, second, repeat)
    val shuffled = listOf(repeat, first, second)
    fun snapshot(index: Int, entries: List<*> = shuffled, mode: String = "Random") =
        constructor.newInstance(modes.getValue(mode), normal, 0, entries, index, true)

    val view = checkNotNull(order.read(snapshot(1)))
    check(view.entries.map(order::id) == listOf(30, 10, 20))
    check(view.index == 1 && order.media(view.entries[view.index]) == "A")
    check(order.read(snapshot(2))?.index == 2)
    check(order.position(snapshot(1), 0, repeat) == 0)
    check(order.position(snapshot(1, listOf(second, first, repeat)), 0, repeat) == 2)
    check(order.position(snapshot(0, listOf(first, second)), 0, repeat) == null)
    check(order.read(snapshot(-1, emptyList<Any>())) == null)
    check(order.read(snapshot(3)) == null)
    for (mode in modes.keys - "Random") {
        check(order.read(snapshot(0, mode = mode)) == null)
        check(order.position(snapshot(0, mode = mode), 0, first) == null)
    }
    val track = Class.forName("com.xuncorp.pisces.PiscesMediaItem").constructors.single()
    val songs = listOf("Third", "First", "Second").mapIndexed { i, title ->
        order.item.constructors.single().newInstance(i, track.newInstance(title, title, "Artist", "Album", "", "test"))
    }
    val panel = checkNotNull(order.read(snapshot(1, songs)))
    var clicked = -1
    val scene = ImageComposeScene(360, 500) {
        SaltTheme { popup.Panel(panel, { error("Unexpected clear") }) { index, _ -> clicked = index } }
    }
    try {
        repeat(3) { scene.render().close() }
        val nodes = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        val labels = nodes.sortedBy { it.boundsInRoot.top }.flatMap {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text }
        }
        check("随机播放  2/3" in labels && labels.filter { it in setOf("Third", "First", "Second") } ==
            listOf("Third", "First", "Second")) { labels }
        val rows = nodes.filter { it.boundsInRoot.width > 200 && it.config.contains(SemanticsActions.OnClick) }
        check(rows.size == 3)
        val point = rows.maxBy { it.boundsInRoot.top }.boundsInRoot.center
        repeat(2) { tap ->
            val time = 1000L + tap * 120L
            scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true),
                button = PointerButton.Primary, timeMillis = time)
            scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(),
                button = PointerButton.Primary, timeMillis = time + 40)
            scene.render().close()
        }
        check(clicked == 2) { "Click $clicked, ${rows.map { it.boundsInRoot }}" }
    } finally {
        scene.close()
    }
    popup.close()
    check(registrar.registered.isEmpty())
    println("Checked SPW queue hooks, shuffle order, duplicate entries, mode changes and stale clicks")
}
