package dev.gaboron.enhancement.sidebar

import androidx.compose.runtime.Composer
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.lang.classfile.ClassFile
import java.lang.classfile.MethodModel
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.net.JarURLConnection
import java.util.jar.JarFile

internal class Site(val method: Method, val caller: String) {
    val parameters = method.parameterTypes.takeWhile { it != Composer::class.java }.map { it.name }
}

/** Resolve the desktop call sites before registering any replacements. SPW relocates UI classes between builds. */
internal class SidebarBindings private constructor(
    val surface: Site,
    val content: Site,
    val sidebar: Site,
    val provider: Site,
    val navigation: ProvidableCompositionLocal<Any>,
    val pushWidth: ProvidableCompositionLocal<Dp?>,
    val expandedWidth: Dp,
    val style: CompactStyle,
    val expandedGetter: Method,
) {
    fun isExpanded(state: Any) = expandedGetter.invoke(state) as Boolean

    companion object {
        fun resolve(host: Class<*>): SidebarBindings {
            val loader = host.classLoader
            val resource = checkNotNull(host.getResource("/" + host.name.replace('.', '/') + ".class"))
            val connection = resource.openConnection() as JarURLConnection
            connection.useCaches = false
            val methods = connection.jarFile.use(::desktopMethods)

            fun marked(name: String): MethodModel {
                val marker = "com.xuncorp.voxzen.ui.main.$name ("
                return methods.singleOrNull { method ->
                    method.code().get().any { it is ConstantInstruction && it.constantValue().toString().startsWith(marker) }
                } ?: error("找不到唯一的 SPW 界面入口 $name")
            }

            fun resolve(owner: String, name: String, descriptor: String): Method {
                val type = MethodType.fromMethodDescriptorString(descriptor, loader)
                return Class.forName(owner.replace('/', '.'), false, loader)
                    .getDeclaredMethod(name, *type.parameterArray()).also { check(it.trySetAccessible()) }
            }
            fun MethodModel.target() = resolve(owner(), methodName().stringValue(), methodType().stringValue())
            fun InvokeInstruction.target() = resolve(owner().asInternalName(), name().stringValue(), type().stringValue())

            val surface = marked("surface.MainSurface")
            val content = marked("NavigationContent")
            val sidebar = marked("sidebar.Sidebar")
            val overlay = marked("NavigationSidebarOverlay")
            val style = marked("sidebar.sidebarItemStyle")
            val window = methods.single { method ->
                method.owner() != surface.owner() && method.calls().any {
                    it.owner().asInternalName() == surface.owner() && it.name() == surface.methodName() &&
                        it.type() == surface.methodType()
                }
            }
            val surfaceMethod = surface.target()
            val contentMethod = content.target()
            val sidebarMethod = sidebar.target()
            check(surfaceMethod.parameterCount == 5 && surfaceMethod.parameterTypes[3] == Composer::class.java)
            check(contentMethod.parameterCount == 7 && contentMethod.parameterTypes[1] == Modifier::class.java &&
                contentMethod.parameterTypes.slice(2..4) == listOf(Float::class.java, Float::class.java, Composer::class.java))
            check(sidebarMethod.parameterCount == 6 && sidebarMethod.parameterTypes[0] == Modifier::class.java &&
                sidebarMethod.parameterTypes[1] == Float::class.java && sidebarMethod.parameterTypes[3] == Composer::class.java)
            val provider = sidebar.calls().single {
                it.owner().asInternalName() == "androidx/compose/runtime/CompositionLocalKt" &&
                    it.name().equalsString("CompositionLocalProvider") && it.type().stringValue().startsWith("([Landroidx/compose/runtime/ProvidedValue;")
            }.target()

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
            @Suppress("UNCHECKED_CAST")
            return SidebarBindings(
                Site(surfaceMethod, window.owner().replace('/', '.')),
                Site(contentMethod, surfaceMethod.declaringClass.name),
                Site(sidebarMethod, overlay.owner().replace('/', '.')),
                Site(provider, sidebarMethod.declaringClass.name),
                locals[0].target().invoke(null) as ProvidableCompositionLocal<Any>,
                locals[1].target().invoke(null) as ProvidableCompositionLocal<Dp?>,
                width.dp, CompactStyle(style.target()), expanded
            )
        }

        private fun MethodModel.owner() = parent().get().thisClass().asInternalName()
        private fun MethodModel.calls() = code().get().filterIsInstance<InvokeInstruction>()

        private fun desktopMethods(jar: JarFile): List<MethodModel> {
            val parser = ClassFile.of()
            return jar.entries().asSequence()
                .filter { it.name.startsWith("androidx/compose/ui/") && it.name.endsWith(".class") &&
                    it.name.lastIndexOf('/') == "androidx/compose/ui".length && '$' !in it.name }
                .flatMap { entry ->
                    val bytes = jar.getInputStream(entry).use { it.readBytes() }
                    if ("com.xuncorp.voxzen.ui.main." in bytes.toString(Charsets.ISO_8859_1)) {
                        parser.parse(bytes).methods().filter { it.code().isPresent }
                    } else emptyList()
                }.toList()
        }
    }
}
