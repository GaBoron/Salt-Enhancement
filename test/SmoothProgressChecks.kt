@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.unit.Density
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import dev.gaboron.enhancement.ui.WorkshopUi
import dev.gaboron.enhancement.ui.checkWorkshopSites
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassTransform
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.ClassDesc

// Run SPW's native track in isolation. Intercept its drawing callback and capture
// the final seek instead of starting the real audio engine in the test process.
internal object ProgressHook {
    lateinit var feature: SmoothProgress
    lateinit var output: MutableFloatState
    val seeks = mutableListOf<Long>()

    @JvmStatic
    fun seekTo(ms: Long) {
        seeks += ms
    }

    @JvmStatic
    fun setFraction(output: MutableFloatState, fraction: Float) {
        this.output = output
        if (!feature.report(output, fraction)) output.floatValue = fraction
    }

    fun load(ui: DesktopUi, site: Site): Class<*> {
        checkWorkshopSites(after = listOf(site))
        WorkshopUi.checkMethods(feature.setter)
        val caller = site.method.declaringClass
        val bytes = caller.getResourceAsStream("/" + caller.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val parser = ClassFile.of()
        val controller = "com/xuncorp/voxzen/service/PlaybackController"
        val callbacks = ClassDesc.of(ProgressHook::class.java.name)
        val result = parser.transformClass(parser.parse(bytes), ClassTransform.transformingMethodBodies { builder, instruction ->
            when {
                instruction is FieldInstruction && instruction.owner().asInternalName() == controller &&
                    instruction.name().equalsString("INSTANCE") -> Unit
                instruction is InvokeInstruction && instruction.owner().asInternalName() == controller &&
                    instruction.name().equalsString("seekTo") -> builder.invokestatic(callbacks, "seekTo", instruction.typeSymbol())
                instruction is InvokeInstruction &&
                    instruction.owner().asInternalName() == "androidx/compose/runtime/MutableFloatState" &&
                    instruction.name().equalsString("setFloatValue") -> builder.invokestatic(
                        callbacks, "setFraction", instruction.typeSymbol().insertParameterTypes(0, instruction.owner().asSymbol())
                    )
                else -> builder.with(instruction)
            }
        })
        val hover = with(ui) { marked("MiniTimeHoverPopup").target().parameterTypes.first() }
        return object : ClassLoader(caller.classLoader) {
            override fun loadClass(name: String): Class<*> {
                if (!name.startsWith(caller.name + "$") && name != hover.name) return super.loadClass(name)
                findLoadedClass(name)?.let { return it }
                val data = getResourceAsStream(name.replace('.', '/') + ".class")!!.use { it.readBytes() }
                return defineClass(name, data, 0, data.size)
            }

            val transformed = defineClass(caller.name, result, 0, result.size)
        }.transformed
    }
}

@Suppress("UNCHECKED_CAST")
internal suspend fun checkSmoothProgress() {
    val player = LocalPlayer()
    val progress = PlaybackProgress()
    var rate = 1f
    val feature = SmoothProgress { rate }
    ProgressHook.feature = feature
    val ui = DesktopUi(WorkshopApi::class.java, "player.mini")
    val type = ProgressHook.load(ui, feature.site)
    val native = feature.site.method
    val bar = type.getDeclaredMethod(native.name, *native.parameterTypes)
    val local = with(ui) {
        marked("MiniTimeSeekbar").calls().first {
            it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
        }.target().invoke(null) as ProvidableCompositionLocal<Any>
    }
    val geometry = with(ui) { marked("rememberMiniPlayerCapsuleGeometry").target().returnType }
        .constructors.single().newInstance(0f, false, 0f, 0.toByte())
    val haze = with(ui) {
        marked("MiniTimeHoverPopup.<anonymous>").calls().single {
            it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/component/") &&
                it.type().stringValue().endsWith(")Landroidx/compose/ui/Modifier;")
        }.target().declaringClass.methods.single { it.returnType == ProvidableCompositionLocal::class.java }
            .invoke(null) as ProvidableCompositionLocal<Any>
    }
    val hazeState = Class.forName("dev.chrisbanes.haze.HazeState").getConstructor().newInstance()
    suspend fun publish(position: Long, playing: Boolean = true, id: String = "one", duration: Long = 10_000) {
        player.publish(id, position, duration, playing)
        withTimeout(3000) {
            while (!player.current(id, position, duration) || progress.playing.value != playing ||
                (progress.state.value as Enum<*>).name != "Ready") delay(5)
        }
    }
    publish(2000)
    val scene = ImageComposeScene(1000, 24, Density(1f)) {
        CompositionLocalProvider(local provides geometry, haze provides hazeState) {
            bar.invoke(null, Modifier, currentComposer, 0, 0)
            feature.Animate()
        }
    }
    var time = 0L
    fun frame(ms: Long = 16): Int {
        time += ms
        return scene.render(time * 1_000_000).use { image ->
            Bitmap.makeFromImage(image).use { bmp ->
                (999 downTo 0).firstOrNull { x -> (0..23).any { y -> bmp.getColor(x, y) ushr 24 > 40 } } ?: -1
            }
        }
    }
    try {
        // 10 s across 1000 px gives 5 px per 50 ms at normal speed.
        fun frames(count: Int) = List(count) { frame(50) }
        val initial = frames(20)
        publish(3020)
        val moving = initial + frames(20)
        check(moving.first() in 198..201 && moving.last() in 385..405) { "Timing: $moving" }
        check(moving.drop(2).zipWithNext().all { (a, b) -> b - a in 3..7 }) { "Discontinuous: $moving" }
        check(progress.read() == (3020L to 10_000L))
        publish(3020, playing = false)
        val paused = frames(6)
        check(paused.distinct().size == 1 && paused.first() >= moving.last()) { "Pause: $paused" }
        publish(3020)
        val resumed = frames(10)
        check(resumed.first() == paused.last() && resumed.last() - resumed.first() in 35..50) { "Resume: $resumed" }
        check(resumed.zipWithNext().all { (a, b) -> b >= a })
        rate = 2f
        publish(7000)
        val seek = frames(8)
        check(seek[1] in 698..701 && seek.last() - seek[3] in 38..42) { "Seek and speed: $seek" }
        check(frames(30).last() in 948..951 && frame(500) in 948..951) { "Stale progress ran on" }
        publish(9800)
        val end = frames(8)
        check(ProgressHook.output.floatValue == 1f) { "End: $end" }
        rate = 1f
        publish(0, id = "two", duration = 0)
        check(frames(6).drop(2).all { it < 2 }) { "Moved with unknown duration" }
        publish(0, id = "two")
        val next = frames(8)
        check(next.first() < 2 && next.last() in 30..35) { "Track change: $next" }
        publish(2000, id = "two")
        frames(5)
        scene.sendPointerEvent(
            PointerEventType.Press, Offset(450f, 8f),
            buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary
        )
        check(frames(4).all { it in 448..451 })
        scene.sendPointerEvent(PointerEventType.Move, Offset(600f, 8f), buttons = PointerButtons(isPrimaryPressed = true))
        frame()
        publish(3000, id = "two")
        frames(5)
        check(ProgressHook.output.floatValue in 0.595f..0.605f)
        check(ProgressHook.seeks.isEmpty())
        scene.sendPointerEvent(
            PointerEventType.Release, Offset(600f, 8f),
            buttons = PointerButtons(), button = PointerButton.Primary
        )
        scene.sendPointerEvent(PointerEventType.Exit, Offset(600f, 30f))
        val target = ProgressHook.seeks.single()
        check(target in 5950..6050) { "Seek target: $target" }
        publish(target, id = "two")
        val released = frames(10)
        check(released.last() in 630..655) { "Drag release: $released" }
        feature.close()
        val disabled = frames(6)
        check(disabled.all { it in 595..605 }) { "Disable: $disabled" }
        publish(8000, id = "two")
        check(frames(10).drop(2).all { it in 798..801 })
        println("Native seek bar frames, pause, resume, speed, stale samples, track change, drag and disable passed")
    } finally {
        feature.close()
        scene.close()
        player.clear()
        withTimeout(3000) { while (progress.media.value != null) delay(5) }
    }
}
