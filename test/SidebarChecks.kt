@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestNavigation
import dev.gaboron.enhancement.ui.checkWorkshopSites
import org.jetbrains.skia.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

fun main() {
    val ui = DesktopUi(WorkshopApi::class.java)
    val host = SidebarBindings.resolve(ui)
    println("SPW pane width: ${host.expandedWidth}")
    val spacer = ui.iconSpacer()
    checkWorkshopSites(host.surface, host.content, host.provider, after = listOf(host.background, spacer))
    checkSidebarActivation(host, spacer)
    val loader = SidebarHook.load(ui, spacer)
    for (density in listOf(1f, 1.25f, 1.5f, 2f)) {
        renderLineIcons(ui, loader, density)
        renderRows(host, ui, loader, density)
        renderCompactPlaylistFallback(host, ui, loader, density)
    }
}

// Insert the second icon after enabling, then change its drawing without replacing the row.
@Suppress("UNCHECKED_CAST")
private fun renderLineIcons(ui: DesktopUi, loader: ClassLoader, density: Float) {
    val factory = with(ui) { marked("sidebar.sidebarItemStyle").target().inLoader(loader) }
    val layout = factory.declaringClass
    val local = layout.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == ProvidableCompositionLocal::class.java
    }.invoke(null) as ProvidableCompositionLocal<Any>
    val icons = SidebarIcons(SidebarRowNodes())
    val row = with(ui) { marked("sidebar.SidebarItemLayout").target().inLoader(loader) }
    var inserted by mutableStateOf(false)
    var detail by mutableStateOf(false)
    var foreground = 0
    val width = (72 * density).roundToInt()
    val height = (40 * density).roundToInt()
    val scene = ImageComposeScene(width, height * 2, Density(density)) {
        val style = factory.invoke(null, currentComposer)
        foreground = SaltTheme.colors.text.toArgb()
        CompositionLocalProvider(local provides style) {
            LazyColumn {
                item("original") {
                    val square: @Composable BoxScope.() -> Unit = { Box(Modifier.size(20.dp).background(Color.Red)) }
                    row.invoke(null, "", false, null, false, Modifier, null, null, square, currentComposer, 0, 108)
                }
                if (inserted) item("plugin") {
                    val icon: @Composable BoxScope.() -> Unit = {
                        Canvas(Modifier.size(20.dp)) {
                            drawCircle(Color.Blue)
                            if (detail) {
                                drawRect(Color.White, Offset(8.dp.toPx(), 6.dp.toPx()), Size(4.dp.toPx(), 8.dp.toPx()))
                            }
                        }
                    }
                    row.invoke(null, "", false, null, false, Modifier, null, null, icon, currentComposer, 0, 108)
                }
            }
        }
    }
    fun scan(): List<Int> = scene.render().use { image ->
        Bitmap.makeFromImage(image).use { pixels ->
            List(width * 2) { pixels.getColor(it % width, height / 2 + it / width * height) }
        }
    }
    try {
        val original = scan()
        check(original[width / 2] == 0xffff0000.toInt())
        SidebarHook.icons = icons
        val first = scan()
        check(first[width / 2] == 0 && first.any { it ushr 24 > 200 })
        inserted = true
        val second = scan()
        check(second.take(width) == first.take(width) && second[width + width / 2] == 0)
        check(second.drop(width).any { it ushr 24 > 180 })
        detail = true
        val detailed = scan()
        check(detailed.subList(width + width * 5 / 12, width + 7 * width / 12).any { it ushr 24 > 180 })
        // Skia rounds the color channels when unpremultiplying antialiased pixels.
        for (pixel in detailed.filter { it ushr 24 > 180 }) {
            for (shift in listOf(0, 8, 16)) {
                check(abs((pixel shr shift and 255) - (foreground shr shift and 255)) <= 1) {
                    "Unexpected icon color ${pixel.toUInt().toString(16)} for ${foreground.toUInt().toString(16)}"
                }
            }
        }
        SidebarHook.icons = null
        val restored = scan()
        check(restored.take(width) == original.take(width) && restored[width + width / 2] == 0xffffffff.toInt())
        SidebarHook.icons = icons
        check(scan() == detailed) { "Re-enabling outlines changed the drawing" }
    } finally {
        SidebarHook.icons = null
        scene.close()
    }
    println("Line icons, dynamic insertion, inner detail and restoration passed at density $density")
}

@Suppress("UNCHECKED_CAST")
private fun renderRows(host: SidebarBindings, ui: DesktopUi, loader: ClassLoader, density: Float) {
    val sidebar = CompactSidebar(host)
    val icons = SidebarIcons(SidebarRowNodes())
    val styleFactory = with(ui) { marked("sidebar.sidebarItemStyle").target().inLoader(loader) }
    val caption = with(ui) { marked("titlebar.SidebarCaptionButton").target() }
    val layout = styleFactory.declaringClass
    val styleLocal = layout.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == ProvidableCompositionLocal::class.java
    }.invoke(null) as ProvidableCompositionLocal<Any>
    val row = layout.declaredMethods.single { it.parameterCount == 11 && it.returnType == Void.TYPE }
    val styleFields = styleFactory.returnType.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
    val playlistMetrics = layout.declaredMethods.single {
        it.parameterTypes.toList() == styleFields.take(2).map { field -> field.type }
    }
    val platform = styleFactory.returnType.declaredMethods.single { it.returnType.isEnum && it.parameterCount == 0 }
    val dimensions = styleFactory.returnType.declaredMethods.single { it.returnType == playlistMetrics.returnType && it.parameterCount == 0 }
    val navigation = host.expandedGetter.declaringClass
    val current = navigation.constructors.single { it.parameterCount == 2 }
        .newInstance(false, { _: Boolean -> })
    val routes = NativeRoutes(ui, loader)
    var clicks = 0
    var playlistClicks = 0
    var playlistCenter = Offset.Unspecified
    var iconCenter = Offset.Unspecified
    var visible = Float.NaN
    var overlayWidth = Float.NaN
    var measuredWidth = 0f
    val label = "Test navigation"
    val playlistLabel = "Long playlist name with a second line of text"
    val scene = ImageComposeScene(640, 460, Density(density)) {
        CompositionLocalProvider(host.navigation provides current) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                sidebar.Pane {
                    overlayWidth = host.pushWidth.current?.value ?: -1f
                    val style = styleFactory.invoke(null, currentComposer)
                    val content: @Composable () -> Unit = {
                        Column(Modifier.fillMaxSize().onGloballyPositioned {
                            measuredWidth = it.size.width / density
                            check(it.positionInWindow().x / density in -12.5f..0f)
                        }) {
                            routes.Items()
                            val icon: @Composable BoxScope.() -> Unit = {
                                Box(Modifier.size(20.dp).background(Color.Red).onGloballyPositioned {
                                    iconCenter = (it.positionInWindow() + Offset(it.size.width / 2f, it.size.height / 2f)) / density
                                })
                            }
                            row.invoke(null, label, true, null, false, Modifier.clickable { clicks++ },
                                null, null, icon, currentComposer, 0, 108)
                            val currentStyle = styleLocal.current
                            val metrics = playlistMetrics.invoke(null, platform.invoke(currentStyle), dimensions.invoke(currentStyle))
                            val cover: @Composable BoxScope.() -> Unit = {
                                Box(Modifier.size(28.dp).background(Color.Blue).onGloballyPositioned {
                                    playlistCenter = (it.positionInWindow() + Offset(it.size.width / 2f, it.size.height / 2f)) / density
                                })
                            }
                            row.invoke(null, playlistLabel, false, null, false, Modifier.clickable { playlistClicks++ },
                                null, metrics, cover, currentComposer, 0, 4)
                        }
                    }
                    val args = listOf(arrayOf(styleLocal provides style), content)
                    sidebar.PinnedNavigation(page = { visible = it.value }) {
                        sidebar.SidebarPane(args)
                    }
                    if (overlayWidth == 0f) {
                        val hidden: @Composable () -> Unit = { error("Duplicate overlay content") }
                        sidebar.SidebarPane(listOf(args[0], hidden))
                    }
                }
                // Windows places the collapsed button after a 40 dp logo and two 4 dp spacers.
                val buttonX = if (host.isExpanded(current)) 176.dp else 48.dp
                Box(Modifier.absoluteOffset(x = buttonX).height(host.titleHeight)) {
                    caption.invoke(null, null, currentComposer, 0, 1)
                }
            }
        }
    }
    var time = 0L
    fun frame() {
        scene.render(time).close()
        time += 32_000_000L
    }
    fun checkCaption() {
        val y = (12 * density).roundToInt()
        fun scanLine(): List<Int> {
            scene.render(time).use { image ->
                time += 32_000_000L
                Bitmap.makeFromImage(image).use { pixels ->
                    return List((96 * density).roundToInt()) { x -> pixels.getColor(x, y) }
                }
            }
        }
        val before = scanLine()
        scene.sendPointerEvent(PointerEventType.Move, Offset(68f, 20f) * density)
        repeat(8) { frame() }
        val after = scanLine()
        val hover = before.indices.filter { before[it] != after[it] }
        check(hover.isNotEmpty()) { "The native button did not show its hover state" }
        check(hover.first() >= (visible * density).roundToInt()) { "Hover overlaps the sidebar at ${hover.first()}" }
        scene.sendPointerEvent(PointerEventType.Move, Offset(160f, 20f) * density)
    }
    fun checkVisibleIcons(outlined: Boolean = false): Set<Int> {
        var samples = emptySet<Int>()
        scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val x = (iconCenter.x * density).roundToInt()
                val y = (60 * density).roundToInt()
                val colors = buildSet {
                    for (dx in -9..9) for (dy in -9..9) {
                        add(pixels.getColor(x + (dx * density).roundToInt(), y + (dy * density).roundToInt()))
                    }
                }
                check(colors.size > 3) { "The native Track icon is missing: $colors" }
                samples = colors
                check((pixels.getColor(x, (iconCenter.y * density).roundToInt()) == 0xffff0000.toInt()) != outlined) {
                    "The route icon is outside the visible clip"
                }
                val coverY = (playlistCenter.y * density).roundToInt()
                check(pixels.getColor(x, coverY) == 0xff0000ff.toInt()) {
                    "The playlist cover is outside the visible clip"
                }
                // A zero-width Text node can still draw its first glyph outside its bounds.
                val halfHeight = (12 * density).roundToInt()
                if (visible == 48f) for (py in coverY - halfHeight..coverY + halfHeight) {
                    for (px in (39 * density).roundToInt() until (48 * density).roundToInt()) {
                        check(pixels.getColor(px, py) == pixels.getColor(0, py)) {
                            "Playlist text leaked into the compact sidebar at ($px, $py)"
                        }
                    }
                }
            }
        }
        time += 32_000_000L
        return samples
    }
    fun labelWidth(text: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .single { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text }.size.width
    fun click(center: Offset) {
        val point = center * density
        scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
    }
    try {
        SidebarHook.compact = sidebar
        repeat(3) { frame() }
        check(visible == 48f && abs(iconCenter.x - 24f) < 1 && labelWidth(label) == 0)
        check(abs(playlistCenter.x - 24f) < 1 && labelWidth(playlistLabel) == 0)
        val native = checkVisibleIcons()
        SidebarHook.icons = icons
        repeat(2) { frame() }
        check(checkVisibleIcons(outlined = true) != native) { "Track stayed unchanged" }
        check(overlayWidth == 0f && measuredWidth == 72f)
        checkCaption()
        click(Offset(24f, 100f))
        frame()
        check(routes.albumSelected && !host.isExpanded(current))
        click(Offset(24f, 60f))
        frame()
        check(!routes.albumSelected && !host.isExpanded(current))
        val compactY = iconCenter.y
        click(iconCenter)
        click(playlistCenter)
        click(Offset(50f, compactY))
        check(clicks == 1 && playlistClicks == 1)
        click(Offset(46f, 20f))
        check(!host.isExpanded(current))
        click(Offset(68f, 20f))
        check(host.isExpanded(current))
        val widths = List(12) {
            frame()
            check(abs(iconCenter.y - compactY) < 1 && iconCenter.x in 23f..37f)
            visible
        }
        check(widths.zipWithNext().all { (a, b) -> a <= b } && widths.any { it > 48f && it < 220f })
        check(visible == 220f && labelWidth(label) > 0 && labelWidth(playlistLabel) > 0)
        checkVisibleIcons(outlined = true)
        check(overlayWidth == 0f && measuredWidth == 220f)
        click(Offset(72f, compactY))
        check(clicks == 2 && playlistClicks == 1)
        click(Offset(196f, 20f))
        check(!host.isExpanded(current))
        val closing = List(12) {
            frame()
            check(abs(iconCenter.y - compactY) < 1 && iconCenter.x in 23f..37f)
            visible
        }
        check(closing.zipWithNext().all { (a, b) -> a >= b })
        check(visible == 48f && abs(iconCenter.x - 24f) < 1 && labelWidth(label) == 0 && labelWidth(playlistLabel) == 0)
        checkVisibleIcons(outlined = true)
        icons.close()
        repeat(2) { frame() }
        check(checkVisibleIcons() == native) { "Closing the hook did not restore the Track icon" }
        SidebarHook.icons = null
        check(overlayWidth == 0f && measuredWidth == 72f)
        sidebar.close()
        repeat(12) { frame() }
        check(overlayWidth == -1f)
        println("Pinned sidebar, Track / Album navigation, playlist and caption hover passed at density $density")
    } finally {
        SidebarHook.compact = null
        SidebarHook.icons = null
        scene.close()
    }
}

// Even if the native style still carries a non-zero font size (as in multi-line CJK playlist
// rows when style replacement did not apply), the compact rail must keep playlist labels
// unplaced and preserve the compact 36 dp inner row height.
@Suppress("UNCHECKED_CAST")
private fun renderCompactPlaylistFallback(host: SidebarBindings, ui: DesktopUi, loader: ClassLoader, density: Float) {
    val sidebar = CompactSidebar(host)
    val styleFactory = with(ui) { marked("sidebar.sidebarItemStyle").target().inLoader(loader) }
    val layout = styleFactory.declaringClass
    val styleLocal = layout.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == ProvidableCompositionLocal::class.java
    }.invoke(null) as ProvidableCompositionLocal<Any>
    val row = layout.declaredMethods.single { it.parameterCount == 11 && it.returnType == Void.TYPE }
    val styleFields = styleFactory.returnType.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
    val playlistMetrics = layout.declaredMethods.single {
        it.parameterTypes.toList() == styleFields.take(2).map { field -> field.type }
    }
    val platform = styleFactory.returnType.declaredMethods.single { it.returnType.isEnum && it.parameterCount == 0 }
    val dimensions = styleFactory.returnType.declaredMethods.single { it.returnType == playlistMetrics.returnType && it.parameterCount == 0 }
    val navigation = host.expandedGetter.declaringClass
    val expanded = mutableStateOf(false)
    val titles = listOf("原神 原声音乐集", "丝之歌", "许嵩 精选歌单")
    val rowHeights = mutableMapOf<String, Float>()
    val scene = ImageComposeScene((240 * density).roundToInt(), (240 * density).roundToInt(), Density(density)) {
        val nav = remember(expanded.value) {
            navigation.constructors.single { it.parameterCount == 2 }.newInstance(expanded.value, { v: Boolean -> expanded.value = v })
        }
        CompositionLocalProvider(host.navigation provides nav) {
            Box(Modifier.fillMaxSize().background(Color(0xFF384E69)).clipToBounds()) {
                sidebar.Pane {
                    val style = styleFactory.invoke(null, currentComposer)
                    // Intentionally provide the unmodified 13 sp style to simulate style bypass.
                    sidebar.PinnedNavigation(page = {}) {
                        CompositionLocalProvider(styleLocal provides style) {
                            LazyColumn(Modifier.fillMaxSize()) {
                                items(titles.size, key = { titles[it] }) { index ->
                                    val title = titles[index]
                                    val currentStyle = styleLocal.current
                                    val metrics = playlistMetrics.invoke(null, platform.invoke(currentStyle), dimensions.invoke(currentStyle))
                                    val cover: @Composable BoxScope.() -> Unit = { Box(Modifier.size(28.dp).background(Color.Blue)) }
                                    val modifier = Modifier.onGloballyPositioned { rowHeights[title] = it.size.height / density }
                                    row.invoke(null, title, false, null, false, modifier, null, metrics, cover, currentComposer, 0, 4)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    var time = 0L
    fun frame() {
        scene.render(time).close()
        time += 16_000_000L
    }
    fun leakedPixels(): Int {
        scene.render(time).use { image ->
            time += 16_000_000L
            Bitmap.makeFromImage(image).use { pixels ->
                val bg = pixels.getColor(2, (55 * density).roundToInt())
                var count = 0
                val y0 = (host.titleHeight.value * density).roundToInt()
                val x0 = (39 * density).roundToInt()
                val x1 = (48 * density).roundToInt()
                for (y in y0 until image.height) {
                    for (x in x0 until x1) {
                        val c = pixels.getColor(x, y)
                        val diff = abs(((c shr 16) and 255) - ((bg shr 16) and 255)) +
                            abs(((c shr 8) and 255) - ((bg shr 8) and 255)) +
                            abs((c and 255) - (bg and 255))
                        if (diff > 30) count++
                    }
                }
                return count
            }
        }
    }
    fun labelWidth(text: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .single { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text }.size.width
    try {
        repeat(3) { frame() }
        check(leakedPixels() > 0) { "Expected unmodified multi-line playlist text to leak at density $density" }
        check(titles.all { rowHeights.getValue(it) > 36f }) {
            "Expected unmodified multi-line playlist rows to grow past 36 dp at density $density, got $rowHeights"
        }
        SidebarHook.compact = sidebar
        repeat(3) { frame() }
        check(leakedPixels() == 0) { "Compact playlist label still leaked at density $density" }
        check(titles.all { abs(rowHeights.getValue(it) - 36f) < 1f }) {
            "Expected 36 dp compact playlist inner rows at density $density, got $rowHeights"
        }
        check(titles.all { labelWidth(it) == 0 }) { "Expected zero-width labels while collapsed at density $density" }
        expanded.value = true
        repeat(30) { frame() }
        check(titles.all { labelWidth(it) > 0 }) { "Expanding did not restore playlist labels at density $density" }
        expanded.value = false
        repeat(30) { frame() }
        check(leakedPixels() == 0 && titles.all { abs(rowHeights.getValue(it) - 36f) < 1f }) {
            "Re-collapsing leaked playlist labels or expanded row height at density $density: $rowHeights"
        }
        sidebar.close()
        repeat(3) { frame() }
        check(leakedPixels() > 0) { "Closing CompactSidebar did not restore playlist label layout at density $density" }
        println("Compact playlist fallback passed at density $density")
    } finally {
        SidebarHook.compact = null
        scene.close()
    }
}

private class NativeRoutes(desktop: DesktopUi, loader: ClassLoader) {
    private val navigation = TestNavigation()
    private val route = with(desktop) { marked("sidebar.SidebarRouteItem").target().inLoader(loader) }
    private val items = listOf(navigation.track, navigation.album).map { route.parameterTypes[0].constructors.single().newInstance(it) }
    val albumSelected get() = navigation.albumSelected

    @Composable
    fun Items() {
        CompositionLocalProvider(navigation.local provides navigation.navigator) {
            for (item in items) route.invoke(null, item, currentComposer, 0)
        }
    }
}
