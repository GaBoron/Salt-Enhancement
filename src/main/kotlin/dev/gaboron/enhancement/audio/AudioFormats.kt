package dev.gaboron.enhancement.audio

import java.io.File
import java.io.DataInputStream

internal data class AudioFormats(val music: Boolean, val containers: Boolean) {
    val extensions = buildSet {
        if (music) addAll(musicExtensions)
        if (containers) addAll(sharedContainers)
    }

    fun extend(native: List<*>): List<*> {
        val extra = extensions.filterNot { it in native }
        return if (extra.isEmpty()) native else native + extra
    }

    fun canTryAlac(ext: String) =
        (music && ext in alacContainers) || (containers && ext in sharedContainers)

    companion object {
        private val musicExtensions = setOf(
            "mp1", "mp2", "mpa", "wma", "m4b", "m4r", "alac", "adts",
            "aifc", "wave", "bwf", "3ga", "rf64", "amr", "mka", "oga"
        )
        private val alacContainers = setOf("m4a", "alac", "m4b", "m4r")
        val sharedContainers = setOf("mp4", "m4s")
    }
}

// A video with a soundtrack also passes BASS's audio probe. Inspect the track handlers
// without searching compressed data or loading a potentially large movie into memory.
internal fun File.isAudioOnlyMp4(): Boolean = inputStream().use { file ->
    val size = file.channel.size()
    val input = DataInputStream(file.buffered())
    var audio = false
    var remainingBoxes = 16_384
    val path = intArrayOf(0x6d6f6f76, 0x7472616b, 0x6d646961, 0x68646c72) // moov/trak/mdia/hdlr

    // Each successful call consumes exactly its parent payload. Track logical bytes
    // because read-ahead moves the file position beyond the current box.
    fun inspect(bytes: Long, depth: Int): Boolean {
        var remaining = bytes
        while (remaining > 0) {
            if (--remainingBoxes < 0 || remaining < 8) return false
            val shortSize = input.readInt().toUInt().toLong()
            val type = input.readInt()
            val header = if (shortSize == 1L) 16L else 8L
            if (remaining < header) return false
            val length = when (shortSize) {
                0L -> remaining
                1L -> input.readLong()
                else -> shortSize
            }
            if (length < header || length > remaining) return false
            val payload = length - header
            when {
                type != path[depth] -> input.skipNBytes(payload)
                depth < path.lastIndex -> if (!inspect(payload, depth + 1)) return false
                else -> {
                    if (payload < 12) return false
                    input.skipNBytes(8) // FullBox version/flags and pre_defined
                    when (input.readInt()) {
                        0x736f756e -> audio = true // soun
                        0x76696465 -> return false // vide
                    }
                    input.skipNBytes(payload - 12)
                }
            }
            remaining -= length
        }
        return true
    }
    inspect(size, 0) && audio
}
