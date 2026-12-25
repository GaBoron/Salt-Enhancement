package dev.gaboron.enhancement.audio

import java.io.File
import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Resolve SPW's relocated methods from their stable callers, without initializing UI classes. */
internal class AudioBindings(private val loader: ClassLoader) {
    private fun load(name: String) = Class.forName(name, false, loader)

    private fun calls(owner: Class<*>, name: String): List<InvokeInstruction> {
        val resource = "/" + owner.name.replace('.', '/') + ".class"
        val bytes = checkNotNull(owner.getResourceAsStream(resource)).use { it.readBytes() }
        return ClassFile.of().parse(bytes).methods().single { it.methodName().equalsString(name) }
            .code().get().filterIsInstance<InvokeInstruction>()
    }

    private fun InvokeInstruction.target(vararg parameters: Class<*>): Method =
        load(owner().asInternalName().replace('/', '.')).getMethod(name().stringValue(), *parameters)
            .also { check(Modifier.isStatic(it.modifiers)) }

    // File picker, direct import, drag and drop, and folder scans share this filtered list.
    val extensions = calls(load("com.xuncorp.voxzen.desktop.LinuxPortalAppIdentity"), "<clinit>")
        .single { it.type().equalsString("()Ljava/util/List;") && it.owner().asInternalName().startsWith("androidx/") }
        .target().also { method ->
            check(method.returnType == List::class.java)
            check(method.declaringClass.declaredMethods.any {
                it.parameterTypes.contentEquals(arrayOf(File::class.java)) && it.returnType == Sequence::class.java
            })
        }

    val stream = load("com.moriafly.bass.BASS").declaredMethods.single {
        Modifier.isStatic(it.modifiers) && it.returnType == Int::class.java &&
            it.parameterTypes.contentEquals(arrayOf(String::class.java, Long::class.java, Long::class.java, Int::class.java))
    }
    private val vri = load("com.xuncorp.spc.v.Vri")
    // SPW 1.21+ scans tracks through scanAudioTag; readAudioTag also delegates to it.
    val tag = load("com.xuncorp.voxzen.tag.TagParser").declaredMethods.single {
        it.name.substringBefore('$') == "scanAudioTag" &&
            it.parameterTypes.contentEquals(arrayOf(vri))
    }.apply { isAccessible = true }
    private val path = calls(tag.declaringClass, tag.name).single {
        it.owner().asInternalName().startsWith("androidx/") &&
            it.type().equalsString("(Lcom/xuncorp/spc/v/Vri;)Ljava/lang/String;")
    }.target(vri)
    private val scanTag = tag.returnType.getMethod("getTag")
    private val tagType = scanTag.returnType
    private val createScan = tag.returnType.getConstructor(tagType, Boolean::class.java)
    private val duration = tagType.getMethod("getDuration")
    private val replayGain = load("com.xuncorp.voxzen.data.entity.ReplayGain").getConstructor().newInstance()
    private val createTag = tagType.getConstructor(
        String::class.java, String::class.java, String::class.java, String::class.java, String::class.java,
        Int::class.java, Int::class.java, Boolean::class.java,
        Long::class.java, Long::class.java, Long::class.java, Long::class.java,
        Int::class.java, Int::class.java, Float::class.java, replayGain.javaClass
    )

    fun file(location: Any) = File(path.invoke(null, location) as String)

    fun scan(file: File, info: AudioInfo, original: Any?): Any {
        val existing = original?.let { scanTag.invoke(it) }
        if (existing != null && duration.invoke(existing) as Long > 0) return original
        return createScan.newInstance(track(file, info, existing), true)
    }

    fun track(file: File, info: AudioInfo, original: Any?): Any {
        if (original != null && duration.invoke(original) as Long > 0) return original
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
        val bitrate = (attrs.size() * 8000.0 / info.durationMs).toFloat()
        return createTag.newInstance(
            file.nameWithoutExtension, "", file.parentFile?.name.orEmpty(), "", "", 0, 0, true,
            attrs.size(), attrs.creationTime().toMillis(), attrs.lastModifiedTime().toMillis(),
            info.durationMs, info.bits, info.sampleRate, bitrate, replayGain
        )
    }
}
