@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import java.lang.classfile.Instruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.Method

internal class IconBindings(val slot: Method, val size: Method, val metrics: Method) {
    companion object {
        fun resolve(ui: DesktopUi): IconBindings = with(ui) {
            val layout = marked("sidebar.SidebarItemLayout")
            // The icon Box uses Modifier.size(metrics.iconSlotSize). Check the actual
            // consecutive instructions, not just a list of calls or a particular dp value.
            val (getter, size) = layout.code().get().filterIsInstance<Instruction>().zipWithNext().single { (a, b) ->
                a is InvokeInstruction && a.type().equalsString("()J") &&
                    b is InvokeInstruction && b.owner().asInternalName() == "androidx/compose/foundation/layout/SizeKt" &&
                    b.name().stringValue().startsWith("size-") &&
                    b.type().equalsString("(Landroidx/compose/ui/Modifier;J)Landroidx/compose/ui/Modifier;")
            }
            val slot = (getter as InvokeInstruction).target()
            val style = marked("sidebar.sidebarItemStyle").target().returnType
            val metrics = style.declaredMethods.single { it.parameterCount == 0 && it.returnType == slot.declaringClass }
            IconBindings(slot, (size as InvokeInstruction).target(), metrics)
        }
    }
}

internal class IconStyle(val metrics: Any, val effect: RenderEffect)

// Changing the provider invalidates existing rows as well as newly added lazy-list items.
internal val LocalSidebarIcons = staticCompositionLocalOf<IconStyle?> { null }

internal class SidebarIcons(private val host: IconBindings) : AutoCloseable {
    private class Slot(val metrics: Any, val size: Long)
    private val pending = ThreadLocal<Slot>()
    private val handles = mutableListOf<AutoCloseable>()

    fun install(registrar: HookRegistrar) {
        try {
            // Plugins also invoke SidebarItemLayout reflectively. Decorate the shared
            // icon Box instead of replacing a particular caller's Image or Painter.
            handles += registrar.hookMethod(
                host.size.declaringClass.name, host.size.name, host.size.parameterTypes.map { it.name }, 50
            ) {
                after { call ->
                    val metrics = takeSlot(call.args[0], call.args[1]) ?: return@after
                    if (call.throwable != null) return@after
                    val modifier = call.result as? Modifier ?: return@after
                    call.setResult(modifier.withLineIcon(metrics))
                }
            }
            handles += registrar.hookMethod(host.slot.declaringClass.name, host.slot.name, emptyList(), 50) {
                after { call ->
                    val metrics = call.thisObject ?: return@after
                    val size = call.result as? Long ?: return@after
                    if (call.throwable == null) markSlot(metrics, size)
                }
            }
        } catch (failure: Throwable) {
            runCatching(::close).onFailure(failure::addSuppressed)
            throw failure
        }
    }

    fun markSlot(metrics: Any, size: Long) {
        pending.set(Slot(metrics, size))
    }

    // size(DpSize) is shared by Compose. Consume the marker once, even on a mismatch.
    fun takeSlot(receiver: Any?, size: Any?): Any? {
        val slot = pending.get() ?: return null
        pending.remove()
        return if (receiver === Modifier && size == slot.size) slot.metrics else null
    }

    @Composable
    fun style(style: Any): IconStyle? {
        if (!host.metrics.declaringClass.isInstance(style)) return null
        val color = SaltTheme.colors.text
        val density = LocalDensity.current.density
        val effect = remember(color, density) {
            runCatching { lineIconEffect(color, density) }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法绘制线条图标，保留原图标", it)
            }.getOrNull()
        } ?: return null
        return remember(style, effect) { IconStyle(host.metrics.invoke(style), effect) }
    }

    override fun close() {
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除侧栏图标 Hook", it)
            }
        }
        handles.clear()
        pending.remove()
    }
}

internal fun Modifier.withLineIcon(metrics: Any): Modifier = composed {
    val style = LocalSidebarIcons.current
    // Playlists supply their own metrics even when the cover and icon slots are both 28 dp.
    if (style == null || style.metrics !== metrics) this
    else graphicsLayer { renderEffect = style.effect }
}
