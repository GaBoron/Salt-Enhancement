@file:OptIn(
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.moriafly.salt.ui.material.GlassSource
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import java.lang.reflect.Method

internal class VolumeDevicePicker private constructor(
    val site: Site,
    private val devices: Method,
    private val cutout: DeviceMenuCutout?,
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
            val density = LocalDensity.current
            // SaltUI retains the density object on each glass surface. Give only
            // this dropdown a distinct identity without changing its scale.
            val menuDensity = remember(density) { object : Density by density {} }
            cutout?.ClipParent(menuDensity)
            CompositionLocalProvider(LocalDensity provides menuDensity) {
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
            return with(io.github.gaboron.spwhooks.compose.VolumeTargets.resolve(host)) {
                val cutout = runCatching { DeviceMenuCutout(host.classLoader) }.onFailure {
                    System.getLogger(VolumeDevicePicker::class.java.name).log(
                        System.Logger.Level.WARNING, "当前 SaltUI 不支持设备菜单裁剪，沿用原生菜单背景", it
                    )
                }.getOrNull()
                VolumeDevicePicker(site, devices, cutout)
            }
        }
    }
}

// SaltUI clips a parent panel behind submenus, but treats ItemDropdown as
// a separate popup. Reuse its animated glass surface as the parent's cutout.
private class DeviceMenuCutout(loader: ClassLoader) : io.github.gaboron.spwhooks.compose.PopupGlass(loader) {

    @Composable
    fun ClipParent(menuDensity: Density) {
        val main = backdrop.current ?: return
        val panels = surfaces.get(source.get(main)) as? List<*> ?: return
        val menu = panels.firstOrNull { density.invoke(properties.invoke(it)) === menuDensity } ?: return
        val parent = (children.current as? Lazy<*>)?.value as? GlassSource ?: return
        @Suppress("UNCHECKED_CAST")
        val cutouts = surfaces.get(parent) as? MutableList<Any> ?: return
        DisposableEffect(parent, menu) {
            val added = menu !in cutouts && cutouts.add(menu)
            onDispose { if (added) cutouts.remove(menu) }
        }
    }
}
