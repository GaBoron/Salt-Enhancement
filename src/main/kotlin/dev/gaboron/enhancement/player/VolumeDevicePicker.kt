@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.*
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal class VolumeDevicePicker private constructor(
    val site: Site,
    private val devices: Method,
) : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        hook = registrar.replaceComposable(
            site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
        ) { Content() }
    }

    @Composable
    private fun Content() {
        // SPW owns the live output list, follow-system default and saved selection.
        if (active) devices.invoke(null, currentComposer, 0)
        site.method.invoke(null, currentComposer, 0)
    }

    override fun close() {
        active = false
        val handle = hook ?: return
        hook = null
        runCatching { handle.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除音量弹窗 Hook", it)
        }
    }

    companion object {
        fun resolve(host: Class<*>): VolumeDevicePicker {
            // Scope the replacement to the popup's content lambda. The audio
            // settings screen calls the same VolumeItem and already has the picker.
            val caller = with(DesktopUi(host, "player.popup")) {
                marked("VolumePopup").calls().single {
                    it.type().equalsString("()Lkotlin/jvm/functions/Function3;")
                }.owner().asInternalName().replace('/', '.')
            }
            return with(DesktopUi(host, "screen.audioengine")) {
                fun item(name: String) = marked(name).target().also {
                    check(Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE)
                    check(it.parameterTypes.toList() == listOf(Composer::class.java, Int::class.java))
                }
                VolumeDevicePicker(Site(item("VolumeItem"), caller), item("DevicesItem"))
            }
        }
    }
}
