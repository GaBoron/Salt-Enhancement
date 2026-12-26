package dev.gaboron.enhancement.audio
import io.github.gaboron.spwhooks.audio.AudioImportTargets
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

internal class AudioBindings(loader: ClassLoader) : AudioImportTargets(loader) {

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
