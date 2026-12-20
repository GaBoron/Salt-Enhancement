@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import org.jetbrains.skia.Bitmap
import java.lang.classfile.ClassFile
import java.lang.classfile.Instruction
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.net.JarURLConnection
import kotlin.math.abs
import kotlin.math.roundToInt

fun main() {
    val ui = DesktopUi(WorkshopApi::class.java)
    val host = SidebarBindings.resolve(ui)
    println("SPW pane width: ${host.expandedWidth}")
    val icons = IconBindings.resolve(ui)
    checkWorkshopSites(host, ui.sidebarProvider(), icons)
    for (density in listOf(1f, 1.25f, 1.5f, 2f)) {
        renderLineIcons(ui, icons, density)
        renderRows(host, ui, icons, density)
    }
}

// Resolve with the installed Workshop's own call-site checks, without registering a live hook.
private fun checkWorkshopSites(host: SidebarBindings, provider: Site, icons: IconBindings) {
    val api = WorkshopApi::class.java
    val connection = api.getResource("WorkshopApi.class")!!.openConnection() as JarURLConnection
    connection.useCaches = false
    val types = connection.jarFile.use { jar ->
        jar.entries().asSequence().map { it.name }
            .filter { it.startsWith("com/xuncorp/voxzen/workshop/hooks/") && it.endsWith(".class") && '$' !in it }
            .map { api.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }
            .toList()
    }
    val resolver = types.single { type -> type.methods.any { it.parameterTypes.toList() == lookupTypes } }
    val instance = resolver.fields.single { it.type == resolver }.get(null)
    val lookup = resolver.declaredMethods.single { it.parameterTypes.toList() == lookupTypes }
    for (site in listOf(host.surface, host.content, provider)) {
        lookup.invoke(instance, site.method.declaringClass.name, site.method.name, site.caller, site.parameters)
        checkReplacement(site)
    }
    val lookupMethod = resolver.declaredMethods.single {
        it.parameterTypes.toList() == listOf(String::class.java, String::class.java, List::class.java)
    }
    val transformer = types.flatMap { it.constructors.toList() }.single {
        it.parameterTypes.toList() == listOf(Method::class.java)
    }
    val transform = transformer.declaringClass.methods.single { it.returnType == ByteArray::class.java }
    for (method in listOf(icons.slot, icons.size)) {
        val type = method.declaringClass
        lookupMethod.invoke(instance, type.name, method.name, method.parameterTypes.map { it.name })
        val bytes = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val result = transform.invoke(transformer.newInstance(method), type.name, bytes) as ByteArray
        check("WorkshopHookBridge" in result.toString(Charsets.ISO_8859_1)) { "Hook failed for $method" }
    }
    println("Workshop resolved the sidebar call sites and transformed the icon methods")
}

// Resolution alone can succeed even when Workshop takes the native fallback for a nonzero default mask.
private fun checkReplacement(site: Site) {
    val method = site.method
    val trailing = method.parameterCount - site.parameters.size - 1
    if (trailing == 1) return
    check(trailing == 2 && site.parameters.size < 10)
    val path = "/" + site.caller.replace('.', '/') + ".class"
    val caller = ClassFile.of().parse(method.declaringClass.getResourceAsStream(path)!!.use { it.readBytes() })
    val descriptor = MethodType.methodType(method.returnType, method.parameterTypes.toList()).descriptorString()
    val (mask, _) = caller.methods().flatMap { body ->
        body.code().orElse(null)?.filterIsInstance<Instruction>()?.zipWithNext().orEmpty()
    }.single { (_, call) ->
        call is InvokeInstruction && call.owner().asInternalName().replace('/', '.') == method.declaringClass.name &&
            call.name().equalsString(method.name) && call.type().equalsString(descriptor)
    }
    check((mask as? ConstantInstruction)?.constantValue()?.toString() == "0") {
        "Workshop skips the replacement for $method because its default mask is not zero"
    }
}

private val lookupTypes = listOf(String::class.java, String::class.java, String::class.java, List::class.java)

// Reproduce the native icon slot with the modifier that the size hook returns.
// Insert the second icon after enabling, then change its drawing without replacing the row.
@Suppress("UNCHECKED_CAST")
private fun renderLineIcons(ui: DesktopUi, bindings: IconBindings, density: Float) {
    val factory = with(ui) { marked("sidebar.sidebarItemStyle").target() }
    val layout = factory.declaringClass
    val local = layout.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == ProvidableCompositionLocal::class.java
    }.invoke(null) as ProvidableCompositionLocal<Any>
    val icons = SidebarIcons(bindings)
    var enabled by mutableStateOf(false)
    var inserted by mutableStateOf(false)
    var detail by mutableStateOf(false)
    var foreground = 0
    val width = (28 * density).roundToInt()
    val scene = ImageComposeScene(width * 2, width, Density(density)) {
        val style = factory.invoke(null, currentComposer)
        foreground = SaltTheme.colors.text.toArgb()
        val content: @Composable () -> Unit = {
            val metrics = bindings.metrics.invoke(local.current)
            val size = bindings.slot.invoke(metrics) as Long
            fun slot(): Modifier {
                icons.markSlot(metrics, size)
                val result = bindings.size.invoke(null, Modifier, size) as Modifier
                val target = checkNotNull(icons.takeSlot(Modifier, size))
                check(icons.takeSlot(Modifier, size) == null) { "Unrelated size modifier captured" }
                return result.withLineIcon(target)
            }
            Row {
                Box(slot(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Box(Modifier.size(20.dp).background(Color.Red))
                }
                if (inserted) {
                    Box(slot(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        Canvas(Modifier.size(20.dp)) {
                            drawCircle(Color.Blue)
                            if (detail) {
                                drawRect(Color.White, Offset(8.dp.toPx(), 6.dp.toPx()), Size(4.dp.toPx(), 8.dp.toPx()))
                            }
                        }
                    }
                }
            }
        }
        SidebarPane(listOf(arrayOf(local provides style), content), null, if (enabled) icons else null)
    }
    fun scan(): List<Int> = scene.render().use { image ->
        Bitmap.makeFromImage(image).use { pixels ->
            List(width * 2) { pixels.getColor(it, width / 2) }
        }
    }
    try {
        val original = scan()
        check(original[width / 2] == 0xffff0000.toInt())
        enabled = true
        val first = scan()
        check(first[width / 2] == 0 && first.any { it ushr 24 > 200 })
        inserted = true
        val second = scan()
        check(second.take(width) == first.take(width) && second[width + width / 2] == 0)
        check(second.drop(width).any { it ushr 24 > 180 })
        detail = true
        val detailed = scan()
        check(detailed.subList(width + width / 3, width + 2 * width / 3).any { it ushr 24 > 180 })
        // Skia rounds the color channels when unpremultiplying antialiased pixels.
        for (pixel in detailed.filter { it ushr 24 > 180 }) {
            for (shift in listOf(0, 8, 16)) {
                check(abs((pixel shr shift and 255) - (foreground shr shift and 255)) <= 1) {
                    "Unexpected icon color ${pixel.toUInt().toString(16)} for ${foreground.toUInt().toString(16)}"
                }
            }
        }
        enabled = false
        val restored = scan()
        check(restored.take(width) == original.take(width) && restored[width + width / 2] == 0xffffffff.toInt())
    } finally {
        scene.close()
    }
    println("Line icons, dynamic insertion, inner detail and restoration passed at density $density")
}

@Suppress("UNCHECKED_CAST")
private fun renderRows(host: SidebarBindings, ui: DesktopUi, bindings: IconBindings, density: Float) {
    val sidebar = CompactSidebar(host)
    val icons = SidebarIcons(bindings)
    val styleFactory = with(ui) { marked("sidebar.sidebarItemStyle").target() }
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
    val routes = NativeRoutes(ui)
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
                                Box(Modifier.size(28.dp).withLineIcon(metrics).background(Color.Blue).onGloballyPositioned {
                                    playlistCenter = (it.positionInWindow() + Offset(it.size.width / 2f, it.size.height / 2f)) / density
                                })
                            }
                            row.invoke(null, playlistLabel, false, null, false, Modifier.clickable { playlistClicks++ },
                                null, metrics, cover, currentComposer, 0, 4)
                        }
                    }
                    val args = listOf(arrayOf(styleLocal provides style), content)
                    sidebar.PinnedNavigation(page = { visible = it.value }) {
                        SidebarPane(args, sidebar, icons)
                    }
                    if (overlayWidth == 0f) {
                        val hidden: @Composable () -> Unit = { error("Duplicate overlay content") }
                        SidebarPane(listOf(args[0], hidden), sidebar, null)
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
    fun checkVisibleIcons() {
        scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val x = (24 * density).roundToInt()
                val y = (60 * density).roundToInt()
                val colors = buildSet {
                    for (dx in -9..9) for (dy in -9..9) {
                        add(pixels.getColor(x + (dx * density).roundToInt(), y + (dy * density).roundToInt()))
                    }
                }
                check(colors.size > 3) { "The native Track icon is missing: $colors" }
                check(pixels.getColor(x, (iconCenter.y * density).roundToInt()) == 0xffff0000.toInt()) {
                    "The route icon is outside the visible clip"
                }
                val coverY = (playlistCenter.y * density).roundToInt()
                check(pixels.getColor(x, coverY) == 0xff0000ff.toInt()) {
                    "The playlist cover is outside the visible clip"
                }
                // A zero-width Text node can still draw its first glyph outside its bounds.
                val halfHeight = (12 * density).roundToInt()
                for (py in coverY - halfHeight..coverY + halfHeight) {
                    for (px in (39 * density).roundToInt() until (48 * density).roundToInt()) {
                        check(pixels.getColor(px, py) == pixels.getColor(0, py)) {
                            "Playlist text leaked into the compact sidebar at ($px, $py)"
                        }
                    }
                }
            }
        }
        time += 32_000_000L
    }
    fun labelWidth(text: String) = scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)
        .single { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text }.size.width
    fun click(center: Offset) {
        val point = center * density
        scene.sendPointerEvent(PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
    }
    try {
        repeat(3) { frame() }
        check(visible == 48f && abs(iconCenter.x - 24f) < 1 && labelWidth(label) == 0)
        check(abs(playlistCenter.x - 24f) < 1 && labelWidth(playlistLabel) == 0)
        checkVisibleIcons()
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
        checkVisibleIcons()
        check(overlayWidth == 0f && measuredWidth == 72f)
        sidebar.close()
        repeat(12) { frame() }
        check(overlayWidth == -1f)
        println("Pinned sidebar, Track / Album navigation, playlist and caption hover passed at density $density")
    } finally {
        scene.close()
    }
}

private class NativeRoutes(desktop: DesktopUi) {
    private val ui = "com.xuncorp.voxzen.ui."
    private fun instance(name: String, vararg args: Any): Any =
        Class.forName(name).constructors.single { it.parameterCount == args.size }.newInstance(*args)

    private val track = Class.forName(ui + "navigation.ScreenRoute\$Track").getField("INSTANCE").get(null)
    private val album = Class.forName(ui + "navigation.ScreenRoute\$Album").getField("INSTANCE").get(null)
    @Suppress("UNCHECKED_CAST")
    private val history = instance("androidx.navigation3.runtime.NavBackStack") as MutableList<Any>
    private val navigator = run {
        val sheet = instance("com.moriafly.salt.ui.BottomSheetState",
            Class.forName("com.moriafly.salt.ui.BottomSheetValue").getField("Collapsed").get(null),
            Density(1f), tween<Float>(220), { _: Any -> true })
        val player = instance(ui + "component.PlayerSheetState", sheet)
        history.add(track)
        instance(ui + "navigation.Navigator", track, setOf(track, album), history, player)
    }
    @Suppress("UNCHECKED_CAST")
    private val local = Class.forName(ui + "navigation.AppNavigationKt")
        .getMethod("getLocalNavigator").invoke(null) as ProvidableCompositionLocal<Any>
    private val route = with(desktop) { marked("sidebar.SidebarRouteItem").target() }
    private val items = listOf(track, album).map { route.parameterTypes[0].constructors.single().newInstance(it) }
    val albumSelected get() = history.last() == album

    @Composable
    fun Items() {
        CompositionLocalProvider(local provides navigator) {
            for (item in items) route.invoke(null, item, currentComposer, 0)
        }
    }
}
