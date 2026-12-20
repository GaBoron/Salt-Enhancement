@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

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
import java.net.JarURLConnection
import kotlin.math.abs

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
    for (site in listOf(host.surface, host.content, host.sidebar, host.provider)) {
        lookup.invoke(instance, site.method.declaringClass.name, site.method.name, site.caller, site.parameters)
    }
    println("Workshop resolved all sidebar call sites")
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
    var enabled by mutableStateOf(true)
    var clicks = 0
    var playlistClicks = 0
    var playlistCenter = Offset.Unspecified
    var iconCenter = Offset.Unspecified
    var visible = Float.NaN
    val label = "Test navigation"
    val playlistLabel = "Long playlist name with a second line of text"
    val scene = ImageComposeScene(640, 240, Density(density)) {
        CompositionLocalProvider(host.navigation provides current) {
            sidebar.Pane(enabled) {
                val width = host.pushWidth.current ?: 0.dp
                visible = width.value
                val style = host.style.factory.invoke(null, currentComposer)
                val content: @Composable () -> Unit = {
                    Box(Modifier.fillMaxSize().clipToBounds()) {
                        Box(Modifier.width(host.expandedWidth).offset(x = width - host.expandedWidth)) {
                            Column(Modifier.fillMaxSize().visiblePane(width)) {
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
                    }
                }
                sidebar.ProvideStyle(listOf(arrayOf(styleLocal provides style), content))
            }
        }
    }
    var time = 0L
    fun frame() {
        scene.render(time).close()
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
        enabled = false
        repeat(2) { frame() }
        check(visible == 0f)
        println("Native row passed at density $density")
    } finally {
        scene.close()
    }
}
