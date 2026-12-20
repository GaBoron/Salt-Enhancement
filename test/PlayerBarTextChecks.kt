@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestNavigation
import kotlinx.coroutines.delay
import org.jetbrains.skia.Bitmap
import kotlin.math.roundToInt

@Suppress("UNCHECKED_CAST")
internal suspend fun checkPlayerBarText(navigation: TestNavigation, owner: ProvidedValue<*>, scale: Float) {
    val ui = DesktopUi(WorkshopApi::class.java, "player.mini")
    val cover = with(ui) { marked("MiniPlayerCoverItem").target() }
    val locals = with(ui) {
        marked("MiniPlayerCoverItem").calls().filter {
            it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
        }.map { it.target().invoke(null) as ProvidableCompositionLocal<Any> }
    }
    val sheet = navigation.navigator.javaClass.getMethod("getPlayerSheetState").invoke(navigation.navigator)
    val geometry = with(ui) { marked("rememberMiniPlayerCapsuleGeometry").target().returnType }
        .constructors.single().newInstance(1f, false, 0f, 0.toByte())
    val text = PlayerBarText()
    val long = "All The Times (Mandarin Version) - A Long Title"
    loadTrack(long, "short")
    val width = (800 * scale).roundToInt()
    val height = (64 * scale).roundToInt()
    val scene = ImageComposeScene(width, height, Density(scale)) {
        CompositionLocalProvider(owner, locals[0] provides sheet, locals[1] provides geometry) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                cover.invoke(null, {}, Modifier.weight(1f), null, currentComposer, 0, 4)
                Spacer(Modifier.width(240.dp))
                Spacer(Modifier.weight(1f))
                text.Decorate()
            }
        }
    }
    var time = 0L
    fun advance(ms: Long = 16) {
        time += ms
        scene.render(time * 1_000_000).close()
    }

    // Render the real SPW cover. The center controls and menu are blank so any ink
    // outside the cover reveals an unclipped marquee, even mid-cycle.
    fun frame(ms: Long = 16): Labels {
        time += ms
        return scene.render(time * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                val split = (34 * scale).roundToInt()
                fun ink(lines: IntRange) = buildList {
                    for (y in lines) for (x in 0 until width) {
                        if (bmp.getColor(x, y) ushr 24 > 30) {
                            check(x >= 74 * scale && x < 280 * scale) { "Text outside the cover at $x, $y" }
                            add(y * width + x)
                        }
                    }
                }
                Labels(ink(0 until split), ink(split until height))
            }
        }
    }
    try {
        repeat(3) { advance() }
        val start = frame()
        check(start.title.isNotEmpty() && start.artist.isNotEmpty())
        check(frame(500) == start)
        val moving = frame(1500)
        check(moving.title != start.title && moving.artist == start.artist)
        // Find the next pause at the beginning without assuming a particular font width.
        check((1..60).any { frame(500) == start }) { "Title did not loop" }
        check(frame(1800).title != start.title)

        loadTrack("short", long)
        repeat(3) { advance() }
        val switched = frame()
        check(frame(500) == switched)
        val scrolling = frame(1500)
        check(scrolling.title == switched.title && scrolling.artist != switched.artist)

        loadTrack(long, long + " II")
        repeat(3) { advance() }
        val both = frame()
        check(both.title == start.title && both.artist == switched.artist)
        val later = frame(2000)
        check(later.title != both.title && later.artist != both.artist)

        if (scale == 1f) {
            scene.sendPointerEvent(PointerEventType.Move, Offset(100f, 20f))
            advance()
            delay(1100) // SPW waits one second before showing the mouse hints.
            repeat(6) { advance(150) }
            val hints = frame()
            check(hints.artist != both.artist && frame(500).artist == hints.artist)
            scene.sendPointerEvent(PointerEventType.Move, Offset(400f, 20f))
            repeat(6) { advance(150) }
            check(frame().artist == both.artist && frame(2000).artist != both.artist)
        }
        text.close()
        repeat(3) { advance() }
        val disabled = frame()
        check(frame(2000) == disabled && frame(2000) == disabled)
        println("Native player labels, marquee bounds, track changes and disable passed at density $scale")
    } finally {
        scene.close()
    }
}

private data class Labels(val title: List<Int>, val artist: List<Int>)
