@file:OptIn(androidx.compose.runtime.InternalComposeApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.BottomSheetState
import com.moriafly.salt.ui.BottomSheetValue
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestLyricsHost
import dev.gaboron.enhancement.ui.TestNavigation
import io.github.gaboron.spwhooks.compose.MiniPlayerLocator
import kotlinx.coroutines.delay
import org.jetbrains.skia.Bitmap
import java.lang.reflect.Proxy
import kotlin.math.roundToInt

@Suppress("UNCHECKED_CAST")
internal suspend fun checkPlayerBarText(navigation: TestNavigation, owner: ProvidedValue<*>, scale: Float) {
    val ui = DesktopUi(WorkshopApi::class.java, "player.mini")
    val cover = with(ui) { marked("MiniPlayerCoverItem").target() }
    val lyricLocal = with(ui) {
        val coverOwner = marked("MiniPlayerCoverItem").owner()
        methods.filter { it.owner() == coverOwner }.flatMap { it.calls() }.single {
            it.owner().asInternalName().contains("/screen/lyrics/") &&
                it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
        }.target().invoke(null) as ProvidableCompositionLocal<Any?>
    }
    // Drive native subtitle transitions without a playback service.
    val subtitle = with(DesktopUi(WorkshopApi::class.java, "screen.lyrics")) {
        marked("DesktopLyricsUi.MiniPlayerSubtitle").target().apply { isAccessible = true }
    }
    val type = subtitle.declaringClass
    val renderer = type.fields.single { it.type == type }.get(null)
    val selection = subtitle.parameterTypes.first().constructors.single()
    var selected by mutableStateOf<Any?>(null)
    fun selectLine(start: Long, value: String) {
        val line = TestLyricsHost.line(start, start + 2000, value)
        selected = selection.newInstance(line, null, null)
    }
    val lyrics = Proxy.newProxyInstance(type.classLoader, type.interfaces) { proxy, method, args ->
        when (method.name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args[0]
            "toString" -> "Test mini lyrics"
            else -> subtitle.invoke(renderer, selected, args[1], args[2], 0)
        }
    }
    var showLyrics by mutableStateOf(false)
    val locals = with(ui) {
        marked("MiniPlayerCoverItem").calls().filter {
            it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
        }.map { it.target().invoke(null) as ProvidableCompositionLocal<Any> }
    }
    val sheet = navigation.navigator.javaClass.getMethod("getPlayerSheetState").invoke(navigation.navigator)
    var currentSheet by mutableStateOf(sheet)
    val expandedSheet = sheet.javaClass.constructors.single().newInstance(
        BottomSheetState(BottomSheetValue.Expanded, Density(scale), tween(220)) { true }
    )
    val geometry = with(ui) { marked("rememberMiniPlayerCapsuleGeometry").target().returnType }
        .constructors.single().newInstance(1f, false, 0f, 0.toByte())
    val text = PlayerBarText(PlayerBarTextMode.Native)
    var alpha by mutableFloatStateOf(1f)
    var barWidth by mutableIntStateOf(800)
    val long = "All The Times (Mandarin Version) - A Long Title"
    val width = (800 * scale).roundToInt()
    val height = (64 * scale).roundToInt()
    val locator = MiniPlayerLocator()
    lateinit var row: LayoutInfo
    fun nodes() = checkNotNull(locator.locate(row))
    @Composable
    fun CoverHost(modifier: Modifier) {
        CompositionLocalProvider(
            locals[0] provides currentSheet,
            lyricLocal provides if (showLyrics) lyrics else null
        ) {
            cover.invoke(null, {}, modifier, null, currentComposer, 0, 4)
        }
    }
    val scene = ImageComposeScene(width, height, Density(scale)) {
        CompositionLocalProvider(owner, locals[1] provides geometry) {
            Row(
                Modifier.wrapContentWidth(Alignment.Start).width(barWidth.dp).fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverHost(Modifier.weight(1f))
                Spacer(Modifier.width(240.dp))
                Spacer(Modifier.weight(1f))
                currentComposer.apply<Unit, Any>(Unit) { row = this as LayoutInfo }
                text.Decorate { alpha }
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
    fun frame(ms: Long = 16, expanded: Boolean = false): Labels {
        time += ms
        val end = if (expanded) barWidth - 20 else (barWidth - 240) / 2
        return scene.render(time * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                val split = (34 * scale).roundToInt()
                fun ink(lines: IntRange) = buildList {
                    for (y in lines) for (x in 0 until width) {
                        if (bmp.getColor(x, y) ushr 24 > 30) {
                            if (currentSheet == sheet) {
                                check(x >= 74 * scale && x < end * scale) { "Text outside the expected area at $x, $y" }
                            }
                            add(y * width + x)
                        }
                    }
                }
                Labels(ink(0 until split), ink(split until height))
            }
        }
    }
    try {
        text.mode = PlayerBarTextMode.select(marquee = true, expand = false)
        loadTrack(long, "short")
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
            val original = checkNotNull(nodes().artist)
            scene.sendPointerEvent(PointerEventType.Move, Offset(100f, 20f))
            advance()
            delay(1100) // SPW waits one second before showing the mouse hints.
            repeat(6) { advance(150) }
            val hints = frame()
            check(nodes().hints != null && nodes().artist == null && nodes().timeRow == null)
            check(hints.artist != both.artist && frame(500).artist == hints.artist)
            scene.sendPointerEvent(PointerEventType.Move, Offset(400f, 20f))
            repeat(6) { advance(150) }
            check(checkNotNull(nodes().artist) !== original && nodes().hints == null)
            check(frame().artist == both.artist && frame(2000).artist != both.artist)

            currentSheet = expandedSheet
            repeat(12) { advance(100) }
            check(nodes().expanded == true && nodes().timeRow != null)
            currentSheet = sheet
            repeat(12) { advance(100) }
            val returned = frame()
            val returnedLater = frame(2000)
            check(returnedLater.title != returned.title) { "Title marquee lost after returning from expanded player" }
            check(returnedLater.artist != returned.artist) { "Artist marquee lost after returning from expanded player" }
        }
        text.mode = PlayerBarTextMode.select(marquee = true, expand = true)
        repeat(3) { advance() }
        val normal = frame()
        check(normal == frame(2500))
        alpha = 0.01f
        check(frame() == normal)
        alpha = 0f
        fun rightEdge(line: List<Int>) = line.maxOf { it % width } / scale
        val reveal = List(15) { frame(32, expanded = true) }
        val full = reveal.last()
        check(reveal.first() == normal) { "Text jumped on the first frame" }
        for (line in listOf(Labels::title, Labels::artist)) {
            val edges = reveal.map { rightEdge(line(it)) }
            check(edges.first() < 280 && edges.distinct().size >= 5) { "Missing reveal: $edges" }
            check(edges.zipWithNext().all { (a, b) -> b >= a }) { "Reveal went backwards: $edges" }
        }
        check(rightEdge(full.title) > 380 && rightEdge(full.artist) > 310)
        check(frame(2500, expanded = true) == full)
        showLyrics = true
        repeat(8) { advance(100) }
        check(nodes().lyricsContainer != null && nodes().artist == null)
        val subtitleFrame = frame(expanded = true)
        check(rightEdge(subtitleFrame.artist) > 310) { "Mini lyrics stayed compact" }
        loadTrack(long, long.repeat(2))
        repeat(4) { advance(100) }
        check(rightEdge(frame(expanded = true).artist) > 550)
        alpha = 1f
        frame()
        alpha = 0f
        val subtitleEdges = List(15) { rightEdge(frame(32, expanded = true).artist) }
        check(subtitleEdges.distinct().size >= 5 && subtitleEdges.last() > 550 &&
            subtitleEdges.zipWithNext().all { (a, b) -> b >= a }
        ) { "Subtitle reveal: $subtitleEdges" }
        // Both lines start with the same glyph. The native vertical slide must
        // keep its left edge fixed, including the frame that drops the old line.
        val wide = "Wide ".repeat(15)
        selectLine(0L, wide)
        repeat(32) { frame(32, expanded = true) }
        fun leftEdge(line: List<Int>) = line.minOf { it % width }
        val origin = leftEdge(frame(expanded = true).artist)
        for ((index, value) in listOf("Wide", wide).withIndex()) {
            selectLine((index + 1) * 2000L, value)
            val edges = List(64) {
                val pixels = frame(16, expanded = true).artist
                check(leftEdge(pixels) == origin) { "Mini lyric shifted horizontally at frame $it" }
                rightEdge(pixels)
            }
            if (value == wide) {
                check(edges.last() > 450 && edges.dropWhile { it <= 450 }.all { it > 450 }) {
                    "Mini lyric lost its expanded width: $edges"
                }
            }
        }
        selected = null
        loadTrack(long, long + " II")
        showLyrics = false
        repeat(8) { advance(100) }
        check(frame(expanded = true) == full)
        alpha = 0.01f
        check(frame() == normal)
        alpha = 0f
        advance()
        advance()
        val partial = frame(120, expanded = true)
        check(rightEdge(partial.title) in 280f..rightEdge(full.title) && partial != full)
        alpha = 0.01f
        check(frame() == normal) { "Interrupted reveal covered the controls" }
        alpha = 0f
        check(rightEdge(frame(expanded = true).title) < 280)
        repeat(15) { advance(32) }
        check(frame(expanded = true) == full)

        currentSheet = expandedSheet
        repeat(12) { advance(100) }
        check(nodes().expanded == true && nodes().timeRow != null && nodes().hints == null)
        val expandedLabels = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }
        check(long in expandedLabels && long + " II" !in expandedLabels)
        currentSheet = sheet
        repeat(12) { advance(100) }
        check(frame(expanded = true) == full) { "Expansion lost after returning from player" }

        alpha = 1f
        loadTrack(long.repeat(4), "short")
        repeat(3) { advance() }
        val beforeFit = frame()
        alpha = 0f
        val fit = List(15) { frame(32, expanded = true) }
        check(fit.all { it.artist == beforeFit.artist }) { "Short artist moved during expansion" }
        fun titleHeight(labels: Labels) = labels.title.last() / width - labels.title.first() / width
        val heights = fit.map(::titleHeight)
        check(heights.distinct().size >= 3 && heights.first() > heights.last()) { "Abrupt scaling: $heights" }
        check(rightEdge(fit.last().title) > 770)

        loadTrack(long.repeat(4), long.repeat(4))
        repeat(3) { advance() }
        val fitted = frame(expanded = true)
        check(rightEdge(fitted.title) > 770 && rightEdge(fitted.artist) > 770)
        barWidth = 620
        repeat(3) { frame(expanded = true) }
        val narrow = frame(expanded = true)
        check(rightEdge(narrow.title) > 590 && rightEdge(narrow.artist) > 590)
        // Verify expanded playback bar title marquee.
        currentSheet = expandedSheet
        text.mode = PlayerBarTextMode.select(marquee = true, expand = false)
        repeat(12) { advance(100) }
        val expandedStart = frame()
        check(frame(500) == expandedStart) { "Expanded title scrolled before initial delay" }
        check(frame(1500).title != expandedStart.title) { "Expanded title did not scroll when marquee was enabled" }

        text.mode = PlayerBarTextMode.select(marquee = false, expand = false)
        repeat(3) { advance() }
        val expandedStatic = frame()
        check(frame(2000).title == expandedStatic.title) { "Expanded title kept scrolling after marquee was disabled" }

        currentSheet = sheet
        repeat(12) { advance(100) }

        text.mode = PlayerBarTextMode.select(marquee = true, expand = false)
        repeat(3) { frame() }
        val again = frame()
        val next = frame(2000)
        check(next.title != again.title && next.artist != again.artist) { "Marquee did not resume" }
        text.mode = PlayerBarTextMode.select(marquee = false, expand = true)
        repeat(15) { advance(32) }
        check(frame(expanded = true) == narrow)
        text.close()
        repeat(3) { frame() }
        val disabled = frame()
        check(frame(2000) == disabled && frame(2000) == disabled)
        println("Native player labels, marquee, animated reveal, interruption, resize and disable passed at density $scale")
    } finally {
        scene.close()
    }
}

internal data class Labels(val title: List<Int>, val artist: List<Int>)
