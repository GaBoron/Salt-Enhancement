@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import com.xuncorp.spw.workshop.api.*
import com.xuncorp.spw.workshop.api.hook.*
import dev.gaboron.enhancement.EnhancementPlugin
import dev.gaboron.enhancement.ui.Site
import dev.gaboron.enhancement.ui.TestNavigation
import dev.gaboron.enhancement.ui.TestPluginSettings
import dev.gaboron.enhancement.ui.TestUiRegistrar
import dev.gaboron.enhancement.ui.WorkshopUi
import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType

internal fun checkSidebarActivation(host: SidebarBindings, spacer: Site) {
    val layout = setOf(host.provider, host.surface, host.content)
    val layoutWithSpacer = layout + spacer
    fun registrar() = TestUiRegistrar(layout, setOf(host.background, spacer))

    // Toggling the preference should work with a collapsed sidebar and no composition.
    val liveHooks = registrar()
    val settings = TestPluginSettings(liveHooks)
    fun change(pin: Boolean, lines: Boolean) =
        settings.change("compact_sidebar" to pin, "sidebar_line_icons" to lines)
    WorkshopApi.instance = settings
    val plugin = EnhancementPlugin(PluginContext("test.sidebar", "1", ".", "1.20.0", Channel.MS))
    plugin.start()
    try {
        check(liveHooks.registered.isEmpty())
        for (lines in listOf(false, true)) {
            val iconHooks = if (lines) setOf(spacer) else emptySet()
            change(pin = true, lines = lines)
            check(liveHooks.registered.keys == layoutWithSpacer) {
                "Changing the compact setting must install the layout without waiting for a sidebar frame"
            }
            val installed = liveHooks.registered.toMap()
            change(pin = true, lines = lines)
            check(liveHooks.registered == installed)
            change(pin = false, lines = lines)
            check(liveHooks.registered.keys == iconHooks)
        }
        change(pin = true, lines = false)
        check(liveHooks.registered.keys == layoutWithSpacer)
        plugin.stop()
        plugin.start()
        check(liveHooks.registered.keys == setOf(host.background))
    } finally {
        plugin.stop()
    }
    check(liveHooks.registered.isEmpty())

    // During plugin startup the confirmation must finish before its parent is replaced.
    checkStartupObserver(host.background)
    val nav = TestNavigation()
    val route = Class.forName("com.xuncorp.voxzen.ui.navigation.ScreenRoute")
    val enable = Class.forName(route.name + "\$EnableMod")
        .getConstructor(String::class.java, Long::class.javaObjectType)
        .newInstance("dev.gaboron.enhancement", null)
    fun open() = nav.navigator.javaClass.getMethod("navigate", route).invoke(nav.navigator, enable)
    fun dismiss() = nav.navigator.javaClass.getMethod("back").invoke(nav.navigator)

    val backgroundCall = object : UiHookCall() {
        override val thisObject: Any? = null
        override val arguments = emptyList<Any?>()
        override fun getArgument(name: String): Any? = error(name)
    }

    fun activate(confirm: Boolean, cancel: Boolean = false) {
        if (confirm) open()
        val hooks = registrar()
        val sidebar = SidebarEnhancements(hooks)
        sidebar.configure(pin = true, lineIcons = false, starting = true)
        val callback = hooks.registered.getValue(host.background)
        val scene = ImageComposeScene(8, 8) {
            CompositionLocalProvider(nav.local provides nav.navigator) { callback.Content(backgroundCall) }
        }
        try {
            if (confirm) {
                repeat(3) { scene.render().close() }
                check(hooks.registered.keys == setOf(host.background)) { "Layout changed before SPW dismissed EnableMod" }
                if (cancel) sidebar.close()
                dismiss()
            }
            repeat(3) { scene.render().close() }
            if (cancel) {
                check(hooks.registered.isEmpty()) { "Disabled sidebar installed late" }
            } else {
                check(hooks.registered.keys == layoutWithSpacer)
                val installed = hooks.registered.toMap()
                open()
                scene.render().close()
                check(hooks.registered == installed)
                dismiss()
                scene.render().close()
                check(hooks.registered == installed)
            }
        } finally {
            sidebar.close()
            scene.close()
        }
        check(hooks.registered.isEmpty())
    }
    activate(confirm = true)
    activate(confirm = true, cancel = true)
    activate(confirm = false)
    println("Live toggles, independent outlines, enable sheet, cancellation and normal startup passed")
}

// NavigationBackground uses a default modifier. Verify Workshop still emits the
// after-callback at the desktop call site even though a replacement would be skipped.
private fun checkStartupObserver(site: Site) {
    val path = "/" + site.caller.replace('.', '/') + ".class"
    val original = site.method.declaringClass.getResourceAsStream(path)!!.use { it.readBytes() }
    val transformed = ClassFile.of().parse(WorkshopUi.transform(site, original))
    val descriptor = MethodType.methodType(site.method.returnType, site.method.parameterTypes.toList()).descriptorString()
    check(transformed.methods().any { method ->
        val calls = method.code().orElse(null)?.filterIsInstance<InvokeInstruction>().orEmpty()
        val background = calls.indexOfFirst {
            it.owner().asInternalName().replace('/', '.') == site.method.declaringClass.name &&
                it.name().equalsString(site.method.name) && it.type().equalsString(descriptor)
        }
        background >= 0 && calls.drop(background + 1).any { it.name().equalsString("RenderAfter") }
    }) { "Workshop did not attach the startup observer" }
}
