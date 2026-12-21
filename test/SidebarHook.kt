package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.*
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import dev.gaboron.enhancement.ui.WorkshopUi
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassTransform
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.ClassDesc
import java.lang.reflect.Method

// Use Workshop's own transformed row in an isolated loader. Only the dispatch to the
// running plugin manager is replaced, so these checks never register a live hook.
internal object SidebarHook {
    private val rowNodes = SidebarRowNodes()
    var compact by mutableStateOf<CompactSidebar?>(null)
    var icons by mutableStateOf<SidebarIcons?>(null)

    @JvmStatic
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun RenderAfter(id: Int, receiver: Any?, args: Array<Any?>) {
        compact?.DecorateLabel(rowNodes)
        icons?.DecorateIcon()
    }

    fun load(ui: DesktopUi, site: Site): ClassLoader {
        val caller = Class.forName(site.caller)
        val route = with(ui) { marked("sidebar.SidebarRouteItem").target().declaringClass }
        fun bytes(type: Class<*>) =
            type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val result = WorkshopUi.transform(site, bytes(caller))
        val parser = ClassFile.of()
        val redirected = parser.transformClass(parser.parse(result), ClassTransform.transformingMethodBodies { b, instruction ->
            if (instruction is InvokeInstruction && instruction.name().equalsString("RenderAfter") &&
                instruction.owner().asInternalName() == "com/xuncorp/voxzen/workshop/hooks/WorkshopHookBridge") {
                b.invokestatic(ClassDesc.of(SidebarHook::class.java.name), "RenderAfter", instruction.typeSymbol())
            } else b.with(instruction)
        })
        return object : ClassLoader(caller.classLoader) {
            init {
                defineClass(site.caller, redirected, 0, redirected.size)
                val routes = bytes(route)
                defineClass(route.name, routes, 0, routes.size)
            }
        }
    }
}

internal fun Method.inLoader(loader: ClassLoader): Method =
    loader.loadClass(declaringClass.name).getDeclaredMethod(name, *parameterTypes).apply { isAccessible = true }
