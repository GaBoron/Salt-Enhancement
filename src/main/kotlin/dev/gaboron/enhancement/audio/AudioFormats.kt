package dev.gaboron.enhancement.audio

import java.io.File
import java.io.RandomAccessFile

internal data class AudioFormats(val music: Boolean, val containers: Boolean) {
    val extensions = buildSet {
        if (music) addAll(musicReaders.keys)
        if (containers) addAll(sharedContainers)
    }

    fun extend(native: List<*>): List<*> {
        val extra = extensions.filterNot { it in native }
        return if (extra.isEmpty()) native else native + extra
    }

    fun canTryAlac(ext: String) =
        (music && ext in alacContainers) || (containers && ext in sharedContainers)

    /** Reader aliases apply only to imports. Never rename or rewrite the user's file. */
    fun reader(ext: String, type: Int): String? = when (ext) {
        "mp4" -> "mp4"
        "m4s" -> "m4a"
        "oga" -> when (type) {
            0x11200 -> "opus"
            0x10002 -> "ogg"
            else -> null
        }
        else -> musicReaders[ext]
    }

    companion object {
        // Null uses stream metadata when the tag library lacks a suitable parser.
        private val musicReaders = mapOf(
            "mp1" to "mp3", "mp2" to "mp3", "mpa" to "mp3", "wma" to "wma",
            "m4b" to "m4b", "m4r" to "m4a", "alac" to "m4a", "adts" to "aac",
            "aifc" to "aifc", "wave" to "wav", "bwf" to "wav", "3ga" to "m4a",
            "rf64" to null, "amr" to null, "mka" to null, "oga" to null
        )
        private val alacContainers = setOf("m4a", "alac", "m4b", "m4r")
        val sharedContainers = setOf("mp4", "m4s")
    }
}

// A video with a soundtrack also passes BASS's audio probe. Inspect the track handlers
// without searching compressed data or loading a potentially large movie into memory.
internal fun File.isAudioOnlyMp4(): Boolean = RandomAccessFile(this, "r").use { input ->
    var audio = false
    var video = false
    var remainingBoxes = 16_384
    val path = intArrayOf(0x6d6f6f76, 0x7472616b, 0x6d646961, 0x68646c72) // moov/trak/mdia/hdlr

    fun inspect(end: Long, depth: Int): Boolean {
        while (input.filePointer < end) {
            val start = input.filePointer
            if (--remainingBoxes < 0 || end - start < 8) return false
            val size = input.readInt().toUInt().toLong()
            val type = input.readInt()
            val length = when (size) {
                0L -> end - start
                1L -> if (end - start >= 16) input.readLong() else return false
                else -> size
            }
            if (length < input.filePointer - start || length > end - start) return false
            val next = start + length
            if (type == path[depth]) {
                if (depth < path.lastIndex) {
                    if (!inspect(next, depth + 1)) return false
                } else {
                    if (next - input.filePointer < 12) return false
                    input.skipBytes(8) // FullBox version/flags and pre_defined
                    when (input.readInt()) {
                        0x736f756e -> audio = true // soun
                        0x76696465 -> video = true // vide
                    }
                }
            }
            input.seek(next)
        }
        return true
    }
    inspect(input.length(), 0) && audio && !video
}
