@file:OptIn(
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.*
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.material.GlassEffect
import com.moriafly.salt.ui.material.LocalGlassEffect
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
        if (active) {
            // SaltUI blurs the main window, but the volume popup isn't in that
            // capture. Back its transparent pixels so the dB text can't show through.
            val base = SaltTheme.colors.popup.copy(alpha = 1f)
            val effect = when (val glass = SaltTheme.glassEffect) {
                is GlassEffect.Solid -> glass.copy(
                    lightColor = glass.lightColor.copy(alpha = 1f),
                    darkColor = glass.darkColor.copy(alpha = 1f)
                )
                is GlassEffect.Regular -> glass.copy(lightColor = base, darkColor = base)
                else -> GlassEffect.Regular(lightColor = base, darkColor = base)
            }
            CompositionLocalProvider(LocalGlassEffect provides effect) {
                // SPW owns the live output list, follow-system default and saved selection.
                devices.invoke(null, currentComposer, 0)
            }
        }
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
