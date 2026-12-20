@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.ImageComposeScene
import com.xuncorp.spw.workshop.api.hook.*
import dev.gaboron.enhancement.ui.Site
import dev.gaboron.enhancement.ui.TestNavigation

// SPW starts the plugin while EnableMod is still in the back stack. Replacing either
// parent at that point recreates the sheet before its original confirmation can finish.
internal fun checkSidebarActivation(host: SidebarBindings, provider: Site) {
    val nav = TestNavigation()
    val route = Class.forName("com.xuncorp.voxzen.ui.navigation.ScreenRoute")
    val enable = Class.forName(route.name + "\$EnableMod")
        .getConstructor(String::class.java, Long::class.javaObjectType)
        .newInstance("dev.gaboron.enhancement", null)
    fun open() = nav.navigator.javaClass.getMethod("navigate", route).invoke(nav.navigator, enable)
    fun dismiss() = nav.navigator.javaClass.getMethod("back").invoke(nav.navigator)

    val sidebarCall = object : UiHookCall() {
        private val style = compositionLocalOf { Any() }
        private val content: @Composable () -> Unit = {}
        override val thisObject: Any? = null
        override val arguments = listOf(arrayOf(style provides Any()), content)
        override fun getArgument(name: String): Any? = error(name)
    }

    fun activate(confirm: Boolean, cancel: Boolean = false) {
        if (confirm) open()
        val hooks = SidebarRegistrar(listOf(provider, host.surface, host.content))
        val sidebar = CompactSidebar(host)
        sidebar.install(hooks, provider)
        val callback = hooks.registered.getValue(provider)
        val scene = ImageComposeScene(8, 8) {
            CompositionLocalProvider(nav.local provides nav.navigator) { callback.Content(sidebarCall) }
        }
        try {
            if (confirm) {
                repeat(3) { scene.render().close() }
                check(hooks.registered.keys == setOf(provider)) { "Layout changed before SPW dismissed EnableMod" }
                if (cancel) sidebar.close()
                dismiss()
            }
            repeat(3) { scene.render().close() }
            if (cancel) {
                check(hooks.registered.isEmpty()) { "Disabled sidebar installed late" }
            } else {
                check(hooks.registered.keys == setOf(provider, host.surface, host.content))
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
    println("Sidebar activation preserves the enable sheet and handles cancellation and normal startup")
}

private class SidebarRegistrar(private val sites: List<Site>) : HookRegistrar() {
    val registered = mutableMapOf<Site, ComposableHook>()

    override fun replaceComposable(
        className: String, methodName: String, inClass: String, parameterTypes: List<String>?,
        priority: Int, content: ComposableHook
    ): HookHandle {
        val site = sites.single {
            it.method.declaringClass.name == className && it.method.name == methodName &&
                it.caller == inClass && it.parameters == parameterTypes
        }
        check(registered.put(site, content) == null)
        return object : HookHandle {
            override fun unhook() {
                check(registered.remove(site) === content)
            }
        }
    }

    override fun hookMethod(
        className: String, methodName: String, parameterTypes: List<String>?, callback: MethodHook
    ): HookHandle = error(methodName)

    override fun afterComposable(
        className: String, methodName: String, inClass: String, parameterTypes: List<String>?,
        priority: Int, content: ComposableHook
    ): HookHandle = error(methodName)

    override fun <S : Any> appendContent(
        className: String, methodName: String, inClass: String, parameter: String, scopeType: Class<S>,
        parameterTypes: List<String>?, priority: Int, content: ContentHook<S>
    ): HookHandle = error(methodName)
}
