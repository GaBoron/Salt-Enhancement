package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import java.lang.reflect.Method

/** Resolve the desktop call sites before registering any replacements. SPW relocates UI classes between builds. */
internal class SidebarBindings private constructor(
    val surface: Site,
    val content: Site,
    val background: Site,
    val provider: Site,
    val sidebar: Method,
    val titleHeight: Dp,
    val miniPlayer: ProvidableCompositionLocal<Any>,
    val bottomInset: Method,
    val navigation: ProvidableCompositionLocal<Any>,
    val pushWidth: ProvidableCompositionLocal<Dp?>,
    val expandedWidth: Dp,
    val style: CompactStyle,
    val expandedGetter: Method,
    private val navigator: CompositionLocal<Any>,
    private val backStack: Method,
    private val enableMod: Class<*>,
) {
    fun isExpanded(state: Any) = expandedGetter.invoke(state) as Boolean

    @Composable
    fun isEnablingPlugin(): Boolean {
        val routes = backStack.invoke(navigator.current) as List<*>
        return routes.any(enableMod::isInstance)
    }

    companion object {
        fun resolve(ui: DesktopUi): SidebarBindings = with(ui) {
            val surface = marked("surface.MainSurface")
            val content = marked("NavigationContent")
            val sidebar = marked("sidebar.Sidebar")
            val overlay = marked("NavigationSidebarOverlay")
            val scaffold = marked("surface.BottomSheetScaffoldContent")
            val window = methods.single { method ->
                method.owner() != surface.owner() && method.calls().any {
                    it.owner().asInternalName() == surface.owner() && it.name() == surface.methodName() &&
                        it.type() == surface.methodType()
                }
            }
            val surfaceMethod = surface.target()
            val contentMethod = content.target()
            check(surfaceMethod.parameterCount == 5 && surfaceMethod.parameterTypes[3] == Composer::class.java)
            check(contentMethod.parameterCount == 7 && contentMethod.parameterTypes[1] == Modifier::class.java &&
                contentMethod.parameterTypes.slice(2..4) == listOf(Float::class.java, Float::class.java, Composer::class.java))
            val sidebarMethod = sidebar.target()
            check(sidebarMethod.parameterCount == 6 && sidebarMethod.parameterTypes[0] == Modifier::class.java &&
                sidebarMethod.parameterTypes[1] == Float::class.java && sidebarMethod.parameterTypes[3] == Composer::class.java)
            // Read the same top and bottom insets that the desktop overlay passes to Sidebar.
            val titleHeight = overlay.calls().last { it.type().equalsString("()F") }.target().invoke(null) as Float
            check(titleHeight in 20f..80f)
            val miniPlayer = overlay.calls().single {
                it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/player/mini/") &&
                    it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
            }.target()
            val bottomInset = scaffold.calls().takeWhile { it.type() != overlay.methodType() }.last {
                it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/player/mini/") &&
                    it.type().equalsString("()F")
            }.target()
            check(miniPlayer.genericReturnType.typeName.endsWith("<${bottomInset.declaringClass.name}>"))
            // MainSurface reads the navigation state and optional gesture width, then animates SidebarWidth.
            val calls = surface.calls()
            val locals = calls.filter { it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;") }
            val navigationType = locals[0].target().genericReturnType.typeName
            val expanded = calls.first {
                it.type().equalsString("()Z") && navigationType.endsWith("<${it.owner().asInternalName().replace('/', '.')}>")
            }.target()
            val width = calls.first { it.type().equalsString("()F") }.target().invoke(null) as Float
            check(width.isFinite() && width > RailWidth.value)
            check(locals[1].target().genericReturnType.typeName.endsWith("<androidx.compose.ui.unit.Dp>"))
            val navigator = marked("surface.MainSurfaceContent").calls().single {
                it.name().equalsString("getLocalNavigator")
            }.target()
            val loader = navigator.declaringClass.classLoader
            @Suppress("UNCHECKED_CAST")
            SidebarBindings(
                Site(surfaceMethod, window.owner().replace('/', '.')),
                Site(contentMethod, surfaceMethod.declaringClass.name),
                Site(marked("NavigationBackground").target(), scaffold.owner().replace('/', '.')),
                sidebarProvider(),
                sidebarMethod, titleHeight.dp,
                miniPlayer.invoke(null) as ProvidableCompositionLocal<Any>, bottomInset,
                locals[0].target().invoke(null) as ProvidableCompositionLocal<Any>,
                locals[1].target().invoke(null) as ProvidableCompositionLocal<Dp?>,
                width.dp, CompactStyle(marked("sidebar.sidebarItemStyle").target()), expanded,
                navigator.invoke(null) as CompositionLocal<Any>,
                loader.loadClass("com.xuncorp.voxzen.ui.navigation.Navigator").getMethod("getNavBackStack"),
                loader.loadClass("com.xuncorp.voxzen.ui.navigation.ScreenRoute\$EnableMod")
            )
        }
    }
}

private fun DesktopUi.sidebarProvider(): Site {
    val sidebar = marked("sidebar.Sidebar")
    val provider = sidebar.calls().single {
        it.owner().asInternalName() == "androidx/compose/runtime/CompositionLocalKt" &&
            it.name().equalsString("CompositionLocalProvider") &&
            it.type().equalsString("([Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V")
    }.target()
    return Site(provider, sidebar.owner().replace('/', '.'))
}
