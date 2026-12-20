@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.*
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.popup.PopupState
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.WorkshopUi
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassTransform
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.ClassDesc
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType

// Use the host's real popup and device controls, keeping configuration writes
// and audio commands inside this JVM instead of starting the playback service.
internal object VolumeHost {
    lateinit var picker: VolumeDevicePicker
    val registrar by lazy { TestUiRegistrar(setOf(picker.site)) }
    var audioOutputDeviceId by mutableStateOf("follow_system")
    val requests = mutableListOf<String>()
    var volume by mutableFloatStateOf(.1f)
    var lastVolume = 0f
    fun changeDevice(id: String) { requests += id }
    fun updateVolume(value: Float) { volume = value }
    fun changeVolume(value: Float) { lastVolume = value }
    fun encode(key: String, value: Float) { check(key == "volume" && value == lastVolume) }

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
        val isolated = setOf(
            "com/xuncorp/voxzen/service/PlaybackController", "com/xuncorp/voxzen/util/AppConfig",
            "com/xuncorp/voxzen/util/Spkv"
        )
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
    val monitor = Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
    val update = monitor.methods.single { it.name.startsWith("updateOutputDevices") }
    val list = update.genericParameterTypes.single() as ParameterizedType
    val device = (list.actualTypeArguments.single() as Class<*>).constructors.single()
    val headphones = device.newInstance("usb", "USB Headphones", "", true, false, false, 1)
    val speakers = device.newInstance("speakers", "Speakers", "High Definition Audio", true, false, false, 2)
    fun publish(vararg outputs: Any) = update.invoke(monitor.getField("INSTANCE").get(null), outputs.toList())
    val state = PopupState(true)
    val scene = ImageComposeScene(640, 400) {
        SaltTheme {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                Box { popup.invoke(null, state, currentComposer, 0) }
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

        // Devices can appear after opening the popup. A choice made in settings
        // should also be visible immediately, without sending a second command.
        publish(headphones, speakers)
        VolumeHost.audioOutputDeviceId = "speakers"
        render()
        check(labels()[1].first.contains("Speakers") && VolumeHost.requests.isEmpty())
        click(labels()[1].second.center)
        clickLabel("USB Headphones")
        check(VolumeHost.requests == listOf("usb") && VolumeHost.audioOutputDeviceId == "usb")
        check(labels()[1].first == "USB Headphones")
        clickLabel("USB Headphones")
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
        println("Checked the SPW volume popup, device list updates, output selection, follow system, slider and disable")
    } finally {
        VolumeHost.picker.close()
        publish()
        scene.close()
    }
}
