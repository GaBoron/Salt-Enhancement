package dev.gaboron.enhancement.ui

import androidx.compose.runtime.Composer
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

internal class DesktopUi(host: Class<*>, private val section: String = "main") {
    private val loader = host.classLoader
    val methods: List<MethodModel>

    init {
        val resource = checkNotNull(host.getResource("/" + host.name.replace('.', '/') + ".class"))
        val connection = resource.openConnection() as JarURLConnection
        connection.useCaches = false
        methods = connection.jarFile.use(::desktopMethods)
    }

    fun marked(name: String): MethodModel {
        val marker = "com.xuncorp.voxzen.ui.$section.$name ("
        return methods.singleOrNull { method ->
            method.code().get().any { it is ConstantInstruction && it.constantValue().toString().startsWith(marker) }
        } ?: error("找不到唯一的 SPW 界面入口 $name")
    }

    private fun resolve(owner: String, name: String, descriptor: String): Method {
        val type = MethodType.fromMethodDescriptorString(descriptor, loader)
        return Class.forName(owner.replace('/', '.'), false, loader)
            .getDeclaredMethod(name, *type.parameterArray()).also { check(it.trySetAccessible()) }
    }
    fun MethodModel.target() = resolve(owner(), methodName().stringValue(), methodType().stringValue())
    fun InvokeInstruction.target() = resolve(owner().asInternalName(), name().stringValue(), type().stringValue())

    fun MethodModel.owner() = parent().get().thisClass().asInternalName()
    fun MethodModel.calls() = code().get().filterIsInstance<InvokeInstruction>()

    private fun desktopMethods(jar: JarFile): List<MethodModel> {
        val parser = ClassFile.of()
        val prefix = "com.xuncorp.voxzen.ui.$section."
        // These desktop surfaces are relocated into Compose UI in SPW.
        val directory = when (section) {
            "main", "player.popup", "player.queue", "screen.audioengine",
            "screen.track", "screen.artist", "screen.album" -> "androidx/compose/ui/"
            else -> prefix.replace('.', '/')
        }
        return jar.entries().asSequence()
            .filter { it.name.startsWith(directory) && it.name.endsWith(".class") &&
                it.name.lastIndexOf('/') == directory.lastIndex && '$' !in it.name }
            .flatMap { entry ->
                val bytes = jar.getInputStream(entry).use { it.readBytes() }
                if (prefix in bytes.toString(Charsets.ISO_8859_1)) {
                    parser.parse(bytes).methods().filter { it.code().isPresent }
                } else emptyList()
            }.toList()
    }
}
