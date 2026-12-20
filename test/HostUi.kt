package dev.gaboron.enhancement.ui

import androidx.compose.animation.core.tween
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.unit.Density
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.lang.classfile.ClassFile
import java.lang.classfile.Instruction
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.net.JarURLConnection

// Resolve and transform with the installed Workshop, without registering a live hook.
internal fun checkWorkshopSites(vararg replacements: Site, after: List<Site> = emptyList()) {
    (replacements.toList() + after).forEach { WorkshopUi.resolve(it) }
    replacements.forEach(::checkReplacement)
}

internal object WorkshopUi {
    private val api = WorkshopApi::class.java
    private val types = (api.getResource("WorkshopApi.class")!!.openConnection() as JarURLConnection)
        .apply { useCaches = false }.jarFile.use { jar ->
            jar.entries().asSequence().map { it.name }
                .filter { it.startsWith("com/xuncorp/voxzen/workshop/hooks/") && it.endsWith(".class") }
                .map { api.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }
                .toList()
        }
    private val lookup = types.flatMap { it.methods.toList() }.single { it.parameterTypes.toList() == lookupTypes }
    private val resolver = lookup.declaringClass
    private val instance = resolver.fields.single { it.type == resolver }.get(null)

    fun resolve(site: Site): Any =
        lookup.invoke(instance, site.method.declaringClass.name, site.method.name, site.caller, site.parameters)

    fun checkMethods(vararg methods: Method) {
        val methodLookup = resolver.declaredMethods.single {
            it.parameterTypes.toList() == listOf(String::class.java, String::class.java, List::class.java)
        }
        val transformer = types.flatMap { it.constructors.toList() }.single {
            it.parameterTypes.toList() == listOf(Method::class.java)
        }
        val transform = transformer.declaringClass.methods.single { it.returnType == ByteArray::class.java }
        for (method in methods) {
            val type = method.declaringClass
            methodLookup.invoke(instance, type.name, method.name, method.parameterTypes.map { it.name })
            val bytes = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
            val result = transform.invoke(transformer.newInstance(method), type.name, bytes) as ByteArray
            check("WorkshopHookBridge" in result.toString(Charsets.ISO_8859_1)) { "Hook failed for $method" }
        }
    }

    fun transform(site: Site, bytes: ByteArray): ByteArray {
        val resolved = resolve(site)
        val constructors = types.flatMap { it.constructors.toList() }
        val descriptor = constructors.single { it.parameterTypes.toList() == listOf(Int::class.java, resolved.javaClass) }
            .newInstance(1, resolved)
        val transformer = constructors.single {
            it.parameterTypes.toList() == listOf(descriptor.javaClass) &&
                it.declaringClass.methods.any { m -> m.returnType == ByteArray::class.java }
        }.newInstance(descriptor)
        val transform = transformer.javaClass.methods.single { it.returnType == ByteArray::class.java }
        return transform.invoke(transformer, site.caller, bytes) as ByteArray
    }
}

// Resolution alone can succeed even when Workshop takes the native fallback for a nonzero default mask.
private fun checkReplacement(site: Site) {
    val method = site.method
    val trailing = method.parameterCount - site.parameters.size - 1
    if (trailing == 1) return
    check(trailing == 2 && site.parameters.size < 10)
    val path = "/" + site.caller.replace('.', '/') + ".class"
    val caller = ClassFile.of().parse(method.declaringClass.getResourceAsStream(path)!!.use { it.readBytes() })
    val descriptor = MethodType.methodType(method.returnType, method.parameterTypes.toList()).descriptorString()
    val (mask, _) = caller.methods().flatMap { body ->
        body.code().orElse(null)?.filterIsInstance<Instruction>()?.zipWithNext().orEmpty()
    }.single { (_, call) ->
        call is InvokeInstruction && call.owner().asInternalName().replace('/', '.') == method.declaringClass.name &&
            call.name().equalsString(method.name) && call.type().equalsString(descriptor)
    }
    check((mask as? ConstantInstruction)?.constantValue()?.toString() == "0") {
        "Workshop skips the replacement for $method because its default mask is not zero"
    }
}

private val lookupTypes = listOf(String::class.java, String::class.java, String::class.java, List::class.java)

internal class TestNavigation {
    private val ui = "com.xuncorp.voxzen.ui."
    private fun instance(name: String, vararg args: Any): Any =
        Class.forName(name).constructors.single { it.parameterCount == args.size }.newInstance(*args)

    val track = Class.forName(ui + "navigation.ScreenRoute\$Track").getField("INSTANCE").get(null)
    val album = Class.forName(ui + "navigation.ScreenRoute\$Album").getField("INSTANCE").get(null)
    @Suppress("UNCHECKED_CAST")
    private val history = instance("androidx.navigation3.runtime.NavBackStack") as MutableList<Any>
    val navigator = run {
        val sheet = instance("com.moriafly.salt.ui.BottomSheetState",
            Class.forName("com.moriafly.salt.ui.BottomSheetValue").getField("Collapsed").get(null),
            Density(1f), tween<Float>(220), { _: Any -> true })
        val player = instance(ui + "component.PlayerSheetState", sheet)
        history.add(track)
        instance(ui + "navigation.Navigator", track, setOf(track, album), history, player)
    }
    @Suppress("UNCHECKED_CAST")
    val local = Class.forName(ui + "navigation.AppNavigationKt")
        .getMethod("getLocalNavigator").invoke(null) as ProvidableCompositionLocal<Any>
    val albumSelected get() = history.last() == album
}
