@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import org.jetbrains.skia.Bitmap
import java.lang.classfile.ClassFile
import java.lang.classfile.Instruction
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType
import java.net.JarURLConnection
import kotlin.math.abs
import kotlin.math.roundToInt

fun main() {
    val host = SidebarBindings.resolve(WorkshopApi::class.java)
    println("SPW pane width: ${host.expandedWidth}")
    checkWorkshopSites(host)
    for (density in listOf(1f, 1.25f, 1.5f, 2f)) renderRows(host, density)
}

// Resolve with the installed Workshop's own call-site checks, without registering a live hook.
private fun checkWorkshopSites(host: SidebarBindings) {
    val api = WorkshopApi::class.java
    val connection = api.getResource("WorkshopApi.class")!!.openConnection() as JarURLConnection
    connection.useCaches = false
    val resolver = connection.jarFile.use { jar ->
        jar.entries().asSequence().map { it.name }
            .filter { it.startsWith("com/xuncorp/voxzen/workshop/hooks/") && it.endsWith(".class") && '$' !in it }
            .map { api.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }
            .single { type -> type.methods.any { it.parameterTypes.toList() == lookupTypes } }
    }
    val instance = resolver.fields.single { it.type == resolver }.get(null)
    val lookup = resolver.declaredMethods.single { it.parameterTypes.toList() == lookupTypes }
    for (site in listOf(host.surface, host.content, host.provider)) {
        lookup.invoke(instance, site.method.declaringClass.name, site.method.name, site.caller, site.parameters)
        checkReplacement(site)
    }
    val methodLookup = resolver.methods.single { it.parameterTypes.toList() == lookupTypes.drop(1) }
    val hover = host.captionHover
    methodLookup.invoke(instance, hover.declaringClass.name, hover.name, hover.parameterTypes.map { it.name })
    println("Workshop resolved all sidebar call sites")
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

@Suppress("UNCHECKED_CAST")
private fun renderRows(host: SidebarBindings, density: Float) {
    val sidebar = CompactSidebar(host)
    val layout = host.style.factory.declaringClass
    val styleLocal = layout.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == ProvidableCompositionLocal::class.java
    }.invoke(null) as ProvidableCompositionLocal<Any>
    val row = layout.declaredMethods.single { it.parameterCount == 11 && it.returnType == Void.TYPE }
    val styleFields = host.style.type.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
    val playlistMetrics = layout.declaredMethods.single {
        it.parameterTypes.toList() == styleFields.take(2).map { field -> field.type }
    }
    val platform = host.style.type.declaredMethods.single { it.returnType.isEnum && it.parameterCount == 0 }
    val dimensions = host.style.type.declaredMethods.single { it.returnType == playlistMetrics.returnType && it.parameterCount == 0 }
    val navigation = host.expandedGetter.declaringClass
    fun state(expanded: Boolean) = navigation.constructors.single { it.parameterCount == 2 }
        .newInstance(expanded, { _: Boolean -> })
    var current by mutableStateOf(state(false))
    var captionClicks = 0
    var captionCenter = Offset.Unspecified
    var clicks = 0
    var playlistClicks = 0
    var playlistCenter = Offset.Unspecified
    var iconCenter = Offset.Unspecified
    var visible = Float.NaN
    val label = "Test navigation"
    val playlistLabel = "Long playlist name with a second line of text"
    val scene = ImageComposeScene(640, 240, Density(density)) {
        CompositionLocalProvider(host.navigation provides current) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                sidebar.Pane {
                    val width = host.pushWidth.current ?: 0.dp
                    visible = width.value
                    val style = host.style.factory.invoke(null, currentComposer)
                    Box(Modifier.width(host.expandedWidth).fillMaxHeight().offset(x = width - host.expandedWidth)) {
                        // The unmodified host subtree requests the full overlay width, including the title inset.
                        val content: @Composable () -> Unit = {
                            Column(Modifier.fillMaxSize().padding(top = 40.dp)) {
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
                        sidebar.SidebarPane(listOf(arrayOf(styleLocal provides style), content))
                    }
                }
                val buttonX by animateDpAsState(if (host.isExpanded(current)) 176.dp else 48.dp, tween(220))
                Box(Modifier.absoluteOffset(x = buttonX)) {
                    val hover = host.captionHover.invoke(null, Modifier, { _: Boolean -> }) as Modifier
                    Box(sidebar.captionModifier(hover).size(40.dp).clickable { captionClicks++ }.onGloballyPositioned {
                        captionCenter = (it.positionInWindow() + Offset(it.size.width / 2f, it.size.height / 2f)) / density
                    })
                }
            }
        }
    }
    var time = 0L
    fun frame() {
        scene.render(time).close()
        time += 32_000_000L
    }
    fun checkVisibleIcons() {
        scene.render(time).use { image ->
            Bitmap.makeFromImage(image).use { pixels ->
                val x = (28 * density).roundToInt()
                check(pixels.getColor(x, (iconCenter.y * density).roundToInt()) == 0xffff0000.toInt()) {
                    "The route icon is outside the visible clip"
                }
                check(pixels.getColor(x, (playlistCenter.y * density).roundToInt()) == 0xff0000ff.toInt()) {
                    "The playlist cover is outside the visible clip"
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
        check(visible == 56f && abs(iconCenter.x - 28f) < 1 && labelWidth(label) == 0)
        check(abs(playlistCenter.x - 28f) < 1 && labelWidth(playlistLabel) == 0)
        checkVisibleIcons()
        check(abs(captionCenter.x - 84f) < 1)
        click(Offset(54f, 20f))
        check(captionClicks == 0)
        click(Offset(98f, 20f))
        check(captionClicks == 1)
        val compactY = iconCenter.y
        click(iconCenter)
        click(playlistCenter)
        click(Offset(72f, compactY))
        check(clicks == 1 && playlistClicks == 1)
        current = state(true)
        val widths = List(12) {
            frame()
            check(abs(iconCenter.y - compactY) < 1 && iconCenter.x in 27f..37f)
            visible
        }
        check(widths.zipWithNext().all { (a, b) -> a <= b } && widths.any { it > 56f && it < 220f })
        check(visible == 220f && labelWidth(label) > 0 && labelWidth(playlistLabel) > 0)
        check(abs(captionCenter.x - 196f) < 1)
        click(Offset(72f, compactY))
        check(clicks == 2 && playlistClicks == 1)
        current = state(false)
        val closing = List(12) {
            frame()
            check(abs(iconCenter.y - compactY) < 1 && iconCenter.x in 27f..37f)
            visible
        }
        check(closing.zipWithNext().all { (a, b) -> a >= b })
        check(visible == 56f && abs(iconCenter.x - 28f) < 1 && labelWidth(label) == 0 && labelWidth(playlistLabel) == 0)
        checkVisibleIcons()
        check(abs(captionCenter.x - 84f) < 1)
        sidebar.close()
        repeat(12) { frame() }
        check(visible == 0f && abs(captionCenter.x - 68f) < 1)
        println("Clipped overlay, native rows and caption button passed at density $density")
    } finally {
        scene.close()
    }
}
