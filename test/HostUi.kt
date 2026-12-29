@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.ui

import androidx.compose.animation.core.tween
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.unit.Density
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.*
import java.lang.classfile.ClassFile
import java.lang.classfile.Instruction
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.lang.reflect.Modifier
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

    fun transform(site: Site, bytes: ByteArray, replacement: Boolean = false): ByteArray {
        val resolved = resolve(site)
        val constructors = types.flatMap { it.constructors.toList() }
        val descriptor = constructors.single { it.parameterTypes.toList() == listOf(Int::class.java, resolved.javaClass) }
            .newInstance(1, resolved)
        if (replacement) configureReplacement(descriptor, site.method)
        val transformer = constructors.single {
            it.parameterTypes.toList() == listOf(descriptor.javaClass) &&
                it.declaringClass.methods.any { m -> m.returnType == ByteArray::class.java }
        }.newInstance(descriptor)
        val transform = transformer.javaClass.methods.single { it.returnType == ByteArray::class.java }
        return transform.invoke(transformer, site.caller, bytes) as ByteArray
    }

    // Mirror replaceComposable registration. Without the default-mask range
    // Workshop emits only the native call and RenderAfter, even for zero arguments.
    private fun configureReplacement(descriptor: Any, method: Method) {
        val inspect = types.flatMap { it.declaredMethods.toList() }.single {
            it.parameterCount == 6 && it.parameterTypes.take(5) == listOf(
                Int::class.java, String::class.java, String::class.java, String::class.java, Boolean::class.java
            )
        }
        val owner = method.declaringClass.name.replace('.', '/')
        val bytes = method.declaringClass.getResourceAsStream("/$owner.class")!!.use { it.readBytes() }
        val reader = inspect.parameterTypes.last().getConstructor(ByteArray::class.java).newInstance(bytes)
        val signature = MethodType.methodType(method.returnType, method.parameterTypes.toList()).descriptorString()
        check(Modifier.isStatic(method.modifiers))
        val call = inspect.invoke(null, Opcode.INVOKESTATIC.bytecode(), owner, method.name, signature, false, reader)
        val masks = call.javaClass.methods.single { it.returnType == IntRange::class.java }.invoke(call)
        descriptor.javaClass.methods.single { it.parameterTypes.toList() == listOf(IntRange::class.java) }
            .invoke(descriptor, checkNotNull(masks))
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

internal class TestUiRegistrar(
    private val replacements: Set<Site>,
    private val observers: Set<Site> = emptySet(),
    private val methods: Set<Method> = emptySet(),
) : HookRegistrar() {
    val registered = mutableMapOf<Site, ComposableHook>()
    val hookedMethods = mutableMapOf<Method, MethodHook>()

    override fun replaceComposable(
        className: String, methodName: String, inClass: String, parameterTypes: List<String>?,
        priority: Int, content: ComposableHook
    ): HookHandle = register(replacements, className, methodName, inClass, parameterTypes, content)

    override fun afterComposable(
        className: String, methodName: String, inClass: String, parameterTypes: List<String>?,
        priority: Int, content: ComposableHook
    ): HookHandle = register(observers, className, methodName, inClass, parameterTypes, content)

    private fun register(
        sites: Set<Site>, className: String, methodName: String, inClass: String,
        parameterTypes: List<String>?, content: ComposableHook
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
    ): HookHandle {
        val method = methods.single {
            it.declaringClass.name == className && it.name == methodName &&
                it.parameterTypes.map { type -> type.name } == parameterTypes
        }
        check(hookedMethods.put(method, callback) == null)
        return object : HookHandle {
            override fun unhook() {
                check(hookedMethods.remove(method) === callback)
            }
        }
    }

    override fun <S : Any> appendContent(
        className: String, methodName: String, inClass: String, parameter: String, scopeType: Class<S>,
        parameterTypes: List<String>?, priority: Int, content: ContentHook<S>
    ): HookHandle = error(methodName)
}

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

internal object TestLyricsHost {
    private val contentType = Class.forName("com.xuncorp.voxzen.service.PlaybackLyricsContent")
    private val contentFactory: (String?, Any) -> Any = run {
        val twoArg = contentType.declaredConstructors.singleOrNull { it.parameterCount == 2 }
        if (twoArg != null) {
            twoArg.isAccessible = true
            return@run { id: String?, doc: Any -> twoArg.newInstance(id, doc) }
        }
        val defaultCtor = contentType.declaredConstructors.single { ctor ->
            val params = ctor.parameterTypes
            val maskIndex = defaultMaskIndex(params)
            maskIndex != null && maskIndex >= 2
        }
        defaultCtor.isAccessible = true
        val params = defaultCtor.parameterTypes
        val maskIndex = defaultMaskIndex(params)!!
        val mask = ((1 shl maskIndex) - 1) and 3.inv()
        return@run { id: String?, doc: Any ->
            val args = arrayOfNulls<Any?>(params.size)
            args[0] = id
            args[1] = doc
            args[maskIndex] = mask
            defaultCtor.newInstance(*args)
        }
    }
    private val documentType = contentType.getMethod("getDocument").returnType
    private val documentFactory: (String, List<Any>) -> Any = run {
        val simple = documentType.declaredConstructors.singleOrNull {
            it.parameterTypes.toList() == listOf(String::class.java, List::class.java)
        }
        if (simple != null) {
            simple.isAccessible = true
            return@run { text: String, rows: List<Any> -> simple.newInstance(text, rows) }
        }
        val defaultCtor = documentType.declaredConstructors.single { ctor ->
            val params = ctor.parameterTypes
            val maskIndex = defaultMaskIndex(params)
            maskIndex != null && maskIndex >= 2 &&
                params[0] == String::class.java && params[1] == List::class.java
        }
        defaultCtor.isAccessible = true
        val params = defaultCtor.parameterTypes
        val maskIndex = defaultMaskIndex(params)!!
        val mask = ((1 shl maskIndex) - 1) and 3.inv()
        return@run { text: String, rows: List<Any> ->
            val args = arrayOfNulls<Any?>(params.size)
            args[0] = text
            args[1] = rows
            args[maskIndex] = mask
            defaultCtor.newInstance(*args)
        }
    }
    private val lineType = (Class.forName("com.xuncorp.voxzen.service.PlaybackMonitor")
        .getMethod("getLyricsLine").genericReturnType as java.lang.reflect.ParameterizedType)
        .actualTypeArguments.single() as Class<*>
    private val lineCtor = (lineType.constructors.singleOrNull() ?: lineType.declaredConstructors.single { ctor ->
        val params = ctor.parameterTypes
        val maskIndex = defaultMaskIndex(params)
        maskIndex != null && maskIndex >= 4 &&
            params[0] == Long::class.javaPrimitiveType &&
            params[1] == Long::class.javaPrimitiveType &&
            params[2] == List::class.java &&
            params[3] == String::class.java
    }).apply { isAccessible = true }
    private val cellCtor = run {
        val typed = lineType.declaredConstructors.first {
            it.genericParameterTypes.size >= 3 && it.genericParameterTypes[2] is java.lang.reflect.ParameterizedType
        }
        val cellType = (typed.genericParameterTypes[2] as java.lang.reflect.ParameterizedType)
            .actualTypeArguments.single() as Class<*>
        (cellType.declaredConstructors.singleOrNull {
            it.parameterTypes.toList() == listOf(
                Long::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                String::class.java,
            )
        } ?: cellType.constructors.single()).apply { isAccessible = true }
    }

    private fun defaultMaskIndex(params: Array<Class<*>>): Int? = when {
        params.size >= 2 &&
            params.last().name == "kotlin.jvm.internal.DefaultConstructorMarker" &&
            params[params.lastIndex - 1] == Int::class.javaPrimitiveType -> params.lastIndex - 1
        params.isNotEmpty() && params.last() == Int::class.javaPrimitiveType -> params.lastIndex
        else -> null
    }

    fun line(start: Long, end: Long, text: String, translation: String = "译文"): Any {
        val cells = if (text.isEmpty()) emptyList<Any>() else listOf(cellCtor.newInstance(start, end, text))
        val params = lineCtor.parameterTypes
        val maskIndex = defaultMaskIndex(params)
        val args = params.mapIndexed { index, param ->
            when {
                index == 0 -> start
                index == 1 -> end
                index == 2 -> cells
                index == 3 -> translation
                index == maskIndex -> -1 and 0xF.inv()
                param == List::class.java -> emptyList<Any>()
                param == Boolean::class.javaPrimitiveType -> false
                param == Int::class.javaPrimitiveType -> 0xFFFF0
                else -> null
            }
        }
        return lineCtor.newInstance(*args.toTypedArray())
    }

    fun content(id: String?, plainText: String = "", rows: List<Any> = emptyList()): Any =
        contentFactory(id, documentFactory(plainText, rows))
}
