@file:OptIn(androidx.compose.runtime.InternalComposeApi::class, com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.*
import androidx.compose.runtime.internal.ComposableLambda
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType

internal class VolumeDevicePicker private constructor(
    val content: Method,
    private val devices: Method,
) : AutoCloseable {
    private var hook: AutoCloseable? = null
    private var active by mutableStateOf(true)

    fun install(registrar: HookRegistrar) {
        hook = registrar.hookMethod(content.declaringClass.name, content.name, emptyList(), 50) {
            after { call ->
                if (!active || call.throwable != null || call.isOriginalSkipped) return@after
                val original = call.result as? ComposableLambda ?: return@after
                call.setResult(withDevices(original))
            }
        }
    }

    fun withDevices(original: ComposableLambda): @Composable ColumnScope.() -> Unit = {
        // SPW owns the live output list, follow-system default and saved selection.
        if (active) devices.invoke(null, currentComposer, 0)
        original(this, currentComposer, 0)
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
            // VolumeItem is shared with the audio settings screen. Wrap just the
            // popup's Column content so its original slider and dismissal stay intact.
            val content = with(DesktopUi(host, "player.popup")) {
                marked("VolumePopup").calls().single {
                    it.type().equalsString("()Lkotlin/jvm/functions/Function3;")
                }.target()
            }
            val parameters = (content.genericReturnType as ParameterizedType).actualTypeArguments
            val signature = listOf(
                ColumnScope::class.java, Composer::class.java, Int::class.javaObjectType, Unit::class.java
            )
            check(parameters.toList() == signature)
            val devices = with(DesktopUi(host, "screen.audioengine")) {
                marked("DevicesItem").target()
            }
            check(Modifier.isStatic(devices.modifiers) && devices.returnType == Void.TYPE)
            check(devices.parameterTypes.toList() == listOf(Composer::class.java, Int::class.java))
            return VolumeDevicePicker(content, devices)
        }
    }
}
