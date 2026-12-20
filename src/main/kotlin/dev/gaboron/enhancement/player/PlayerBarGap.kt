@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import java.lang.invoke.MethodType
import java.lang.reflect.Method

internal class PlayerBarGap private constructor(
    val site: Site,
    private val navigator: CompositionLocal<Any>,
    private val sheet: Method,
    private val toggle: Method,
) : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        hook = registrar.replaceComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { TrailingContent(it.arguments) }
    }

    @Composable
    internal fun TrailingContent(args: List<Any?>) {
        val modifier = args[1] as Modifier
        if (!active) {
            Menu(args[0], modifier)
            return
        }
        val current = navigator.current
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            val gap = Modifier.weight(1f).fillMaxHeight()
            Spacer(gap.clickable(interactionSource = null, indication = null, onClickLabel = "打开播放页") {
                if (active) toggle.invoke(null, sheet.invoke(current), current)
            })
            // Leave the buttons and end padding at their natural width. The menu's own
            // weighted spacer shrinks to zero, so only its former space handles clicks.
            Menu(args[0], Modifier.width(IntrinsicSize.Max))
        }
    }

    @Composable
    private fun Menu(alpha: Any?, modifier: Modifier) {
        site.method.invoke(null, alpha, modifier, currentComposer, 0, 0)
    }

    override fun close() {
        active = false
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除播放条 Hook", it)
        }
    }

    companion object {
        fun resolve(host: Class<*>): PlayerBarGap {
            val menuSite = with(DesktopUi(host, "player.mini")) {
                val menu = marked("PlatformMiniPlayerTrailingContent").target()
                val parameters = listOf(
                    Function0::class.java, Modifier::class.java, Composer::class.java, Int::class.java, Int::class.java
                )
                check(menu.parameterTypes.toList() == parameters && menu.returnType == Void.TYPE)
                Site(menu, marked("MiniPlayer").owner().replace('/', '.'))
            }
            val navigation = host.classLoader.loadClass("com.xuncorp.voxzen.ui.navigation.Navigator")
            val sheet = navigation.getMethod("getPlayerSheetState")
            val signature = MethodType.methodType(Unit::class.java, sheet.returnType, navigation).descriptorString()
            // Use the cover's native action, including its no-current-track check.
            return with(DesktopUi(host)) {
                val surface = marked("surface.MainSurfaceContent")
                val toggle = methods.single { method ->
                    method.owner() == surface.owner() && method.methodType().equalsString(signature) &&
                        method.calls().any { it.name().equalsString("expandPlayer") }
                }.target()
                val local = surface.calls().single { it.name().equalsString("getLocalNavigator") }.target()
                @Suppress("UNCHECKED_CAST")
                PlayerBarGap(menuSite, local.invoke(null) as CompositionLocal<Any>, sheet, toggle)
            }
        }
    }
}
