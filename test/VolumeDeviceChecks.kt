@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.material.GlassEffect
import com.moriafly.salt.ui.popup.PopupMenuBackdrop
import com.moriafly.salt.ui.popup.PopupState
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.WorkshopUi
import org.jetbrains.skia.Bitmap
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassTransform
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.ClassDesc
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import kotlin.math.abs

// Use the host's real popup and device controls, keeping configuration writes
// and audio commands inside this JVM instead of starting the playback service.
internal object VolumeHost {
    lateinit var picker: VolumeDevicePicker
    val registrar by lazy { TestUiRegistrar(setOf(picker.site)) }
    var audioOutputDeviceId by mutableStateOf("follow_system")
    var engineDeviceId: String? = null
    fun getCurrentDeviceId() = engineDeviceId ?: audioOutputDeviceId
    val requests = mutableListOf<String>()
    var volume by mutableFloatStateOf(.1f)
    var lastVolume = 0f
    var savedVolume = 0f
    fun changeDevice(id: String) { requests += id }
    fun updateVolume(value: Float) { volume = value }
    fun changeVolume(value: Float) { lastVolume = value }
    fun encode(key: String, value: Float) {
        check(key == "volume" && value == lastVolume)
        savedVolume = value
    }

    private val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    private val update = monitor.methods.single { it.name.startsWith("updateOutputDevices") }
    private val list = update.genericParameterTypes.single() as ParameterizedType
    private val device = (list.actualTypeArguments.single() as Class<*>).constructors.single()
    fun device(id: String, name: String, driver: String = "", default: Boolean = false): Any =
        device.newInstance(id, name, driver, true, default, false, if (default) 3 else 1)
    fun publish(vararg outputs: Any) {
        update.invoke(monitor.getField("INSTANCE").get(null), outputs.toList())
    }

    private val isolated = setOf(
        "com/xuncorp/voxzen/service/PlaybackController", "com/xuncorp/voxzen/util/AppConfig",
        "com/xuncorp/voxzen/util/Spkv"
    )
    fun playerVolume() = PlayerVolume(object : ClassLoader(WorkshopApi::class.java.classLoader) {
        override fun loadClass(name: String): Class<*> =
            if (name.replace('.', '/') in isolated) VolumeHost::class.java else super.loadClass(name)
    })

    @JvmStatic
    fun hasReplacement(id: Int): Boolean = id == 1 && picker.site in registrar.registered

    @JvmStatic
    @Composable
    fun RenderReplacement(id: Int, receiver: Any?, args: Array<Any?>) {
        check(id == 1 && receiver == null && args.isEmpty())
        registrar.registered.getValue(picker.site).Content(object : UiHookCall() {
            override val thisObject = receiver
            override val arguments = args.toList()
            override fun getArgument(name: String): Any? = error(name)
        })
    }

    fun loadPopup(): Method {
        val host = WorkshopApi::class.java
        val site = VolumeDevicePicker.resolve(host).site
        val popup = with(DesktopUi(host, "player.popup")) { marked("VolumePopup").target() }
        val parser = ClassFile.of()
        val stub = ClassDesc.of(javaClass.name)
        val redirect = ClassTransform.transformingMethodBodies { b, i ->
            when {
                i is FieldInstruction && i.owner().asInternalName() in isolated ->
                    b.getstatic(stub, "INSTANCE", stub)
                i is InvokeInstruction && i.owner().asInternalName() in isolated ->
                    b.invokevirtual(stub, i.name().stringValue(), i.typeSymbol())
                i is InvokeInstruction && i.owner().asInternalName() == "com/xuncorp/voxzen/workshop/hooks/WorkshopHookBridge" &&
                    i.name().stringValue() in setOf("hasReplacement", "RenderReplacement") ->
                    b.invokestatic(stub, i.name().stringValue(), i.typeSymbol())
                else -> b.with(i)
            }
        }
        val loader = object : ClassLoader(host.classLoader) {
            override fun loadClass(name: String): Class<*> {
                if (!name.startsWith(popup.declaringClass.name + "$")) return super.loadClass(name)
                return findLoadedClass(name) ?: loadCopy(name)
            }

            fun loadCopy(name: String): Class<*> {
                val bytes = getResourceAsStream(name.replace('.', '/') + ".class")!!.use { it.readBytes() }
                val code = if (name == site.caller) WorkshopUi.transform(site, bytes, replacement = true) else bytes
                val result = parser.transformClass(parser.parse(code), redirect)
                return defineClass(name, result, 0, result.size)
            }
        }
        picker = VolumeDevicePicker.resolve(loader.loadCopy(site.method.declaringClass.name))
        loader.loadCopy(site.caller)
        return loader.loadCopy(popup.declaringClass.name).getDeclaredMethod(popup.name, *popup.parameterTypes)
    }
}

internal fun checkVolumeDevices() {
    val popup = VolumeHost.loadPopup()
    val headphones = VolumeHost.device("usb", "USB Headphones")
    val speakers = VolumeHost.device("speakers", "Speakers", "High Definition Audio")
    val state = PopupState(true)
    var wallpaper by mutableStateOf(Color(0xff60721e))
    val scene = ImageComposeScene(460, 270) {
        SaltTheme(configs = SaltConfigs.default(isDarkTheme = true), glassEffect = GlassEffect.Transparent) {
            Box(Modifier.fillMaxSize().background(wallpaper)) {
                PopupMenuBackdrop(Modifier.fillMaxSize()) {
                    // A sharp edge in the main window, behind the part of the
                    // device list that extends beyond the volume popup.
                    Box(Modifier.offset(372.dp, 130.dp).size(4.dp, 20.dp).background(Color.White))
                    Box(Modifier.offset(40.dp, 210.dp)) { popup.invoke(null, state, currentComposer, 0) }
                }
            }
        }
    }
    var time = 0L
    fun render() {
        repeat(12) {
            time += 50_000_000
            scene.render(time).close()
        }
    }
    fun frame(): Bitmap {
        time += 50_000_000
        return scene.render(time).use { Bitmap.makeFromImage(it) }
    }
    fun nodes() = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    fun labels() = nodes().mapNotNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.single()?.text?.let { it to node.boundsInRoot }
    }
    fun slider() = nodes().single { it.config.getOrNull(SemanticsActions.SetProgress) != null }
    fun click(point: Offset) {
        scene.sendPointerEvent(
            PointerEventType.Press, point, buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary
        )
        scene.sendPointerEvent(PointerEventType.Release, point, buttons = PointerButtons(), button = PointerButton.Primary)
        render()
    }
    fun clickLabel(text: String) = click(labels().single { it.first == text }.second.center)

    try {
        render()
        check(labels().size == 2)
        state.dismiss()
        render()
        VolumeHost.picker.install(VolumeHost.registrar)
        state.expend()
        render()
        val initial = labels()
        check(initial.size == 4 && initial[1].second.bottom <= initial[2].second.top) { initial }
        val follow = initial[1].first
        val firstSlider = slider().boundsInRoot
        check(VolumeHost.requests.isEmpty())

        // Devices can appear after opening the popup.
        VolumeHost.publish(headphones, speakers)
        frame().use { before ->
            clickLabel(follow)
            val usb = labels().single { it.first == "USB Headphones" }.second
            frame().use { after ->
                checkMenuBackdrop(before, after, initial.last().second, usb)
                checkGlassColor(after, usb)
            }
            wallpaper = Color(0xff335395)
            render()
            frame().use { checkGlassColor(it, usb) }
        }
        clickLabel("USB Headphones")
        check(VolumeHost.requests == listOf("usb") && VolumeHost.audioOutputDeviceId == "usb")
        check(labels()[1].first == "USB Headphones")

        // A choice made in settings should be visible without sending a second command.
        VolumeHost.audioOutputDeviceId = "speakers"
        render()
        check(labels()[1].first.contains("Speakers") && VolumeHost.requests == listOf("usb"))
        click(labels()[1].second.center)
        clickLabel(follow)
        check(VolumeHost.requests == listOf("usb", "follow_system") && VolumeHost.audioOutputDeviceId == "follow_system")
        check(labels()[1].first == follow && firstSlider == slider().boundsInRoot)
        click(firstSlider.center)
        check(VolumeHost.lastVolume in 0.49f..0.51f)
        VolumeHost.picker.close()
        check(VolumeHost.registrar.registered.isEmpty())
        render()
        check(labels().size == 2 && slider().boundsInRoot == firstSlider)
        check(slider().config[SemanticsProperties.ProgressBarRangeInfo].current == VolumeHost.lastVolume)
        println("Checked the SPW volume popup, menu backdrop, device updates, selection, follow system, slider and disable")
    } finally {
        VolumeHost.picker.close()
        VolumeHost.publish()
        scene.close()
    }
}

private fun checkGlassColor(frame: Bitmap, usb: Rect) {
    // Both the overlap and the overhang should follow the same wallpaper as the window.
    val background = frame.getColor(20, 140)
    for (x in listOf(usb.left.toInt() - 15, 350)) {
        val pixel = frame.getColor(x, 140)
        for (shift in listOf(0, 8, 16)) {
            check(abs((pixel shr shift and 255) - (background shr shift and 255)) < 18) {
                "Device menu changed the glass color at x=$x"
            }
        }
    }
}

private fun checkMenuBackdrop(before: Bitmap, after: Bitmap, volume: Rect, usb: Rect) {
    // White text and the test stripe have a strong blue channel against dark green.
    fun Bitmap.blue(x: Int, y: Int) = getColor(x, y) and 255

    // In the empty gutter left of the device name, the volume text must disappear.
    fun Bitmap.peak() = (usb.left.toInt() - 24 until usb.left.toInt() - 4).maxOf { x ->
        (volume.top.toInt() until volume.bottom.toInt()).maxOf { y -> blue(x, y) }
    }
    check(before.peak() > 200) { "Test menu did not overlap the volume text" }
    check(after.peak() < 130) { "Volume text visible through device menu" }

    // Blur softens the stripe's center and spreads its light beyond the edge.
    check(after.blue(374, 140) < 200 && after.blue(369, 140) > after.blue(350, 140) + 5) {
        "Missing main-window blur behind device menu (b374=${after.blue(374, 140)}, b369=${after.blue(369, 140)}, b350=${after.blue(350, 140)})"
    }
}
