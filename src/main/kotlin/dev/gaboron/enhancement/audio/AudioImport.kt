@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.audio

import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import com.xuncorp.spw.workshop.api.hook.MethodHookBuilder
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import java.io.File
import java.lang.reflect.Method
import java.nio.file.Path

internal class AudioImport(
    private val host: AudioBindings = AudioBindings(WorkshopApi::class.java.classLoader),
    private val decoder: BassDecoder = BassDecoder(Path.of(System.getProperty("compose.application.resources.dir"))),
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()

    @Volatile
    var formats = AudioFormats(false, false)

    fun install(registrar: HookRegistrar) {
        fun hook(method: Method, block: MethodHookBuilder.() -> Unit) {
            handles += registrar.hookMethod(
                method.declaringClass.name, method.name, method.parameterTypes.map { it.name }, 50, block
            )
        }
        try {
            hook(host.stream) {
                after { call ->
                    if (call.throwable != null || call.result != 0 || call.isOriginalSkipped) return@after
                    val (path, offset, length, flags) = call.args
                    if (path !is String || !formats.canTryAlac(File(path).extension.lowercase())) return@after
                    val stream = decoder.openAlac(path, offset as Long, length as Long, flags as Int)
                    if (stream != 0) call.setResult(stream)
                }
            }
            hook(host.tag) { before(::importTag) }
            hook(host.extensions) {
                after { call ->
                    val native = call.result as? List<*> ?: return@after
                    val extended = formats.extend(native)
                    if (extended !== native) call.setResult(extended)
                }
            }
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun importTag(call: MethodHookParam) {
        val location = call.args[0] ?: return
        val selected = formats
        val uri = location.toString()
        if (!uri.startsWith("file://")) return
        val ext = uri.substringAfterLast('.', "").lowercase()
        if (ext !in selected.extensions) return
        val result = try {
            readTrack(host.file(location), ext, selected, call)
        } catch (error: Exception) {
            System.getLogger(javaClass.name).log(System.Logger.Level.DEBUG, "无法导入 .$ext 音频", error)
            null
        }
        call.setResult(result)
    }

    private fun readTrack(file: File, ext: String, selected: AudioFormats, call: MethodHookParam): Any? {
        if (!file.isAbsolute || !file.isFile) return null
        if (ext in AudioFormats.sharedContainers && !file.isAudioOnlyMp4()) return null
        val info = decoder.probe(file, selected.canTryAlac(ext)) ?: return null
        val original = runCatching { call.invokeOriginal() }.getOrNull()
        return host.scan(file, info, original)
    }

    override fun close() {
        formats = AudioFormats(false, false)
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除音频 Hook", it)
            }
        }
        handles.clear()
    }
}
