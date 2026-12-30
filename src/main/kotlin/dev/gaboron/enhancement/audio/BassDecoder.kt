package dev.gaboron.enhancement.audio

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandle
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import kotlin.math.roundToLong

internal data class AudioInfo(val durationMs: Long, val sampleRate: Int, val bits: Int, val type: Int)

/** Use the player's own BASS instance. Only the host may initialize or release its output devices. */
internal class BassDecoder(private val resources: Path) {
    private val bass = SymbolLookup.libraryLookup(resources.resolve("bass.dll"), Arena.ofAuto())
    private val open = bass.streamFunction("BASS_StreamCreateFile")
    private val free = bass.function("BASS_StreamFree", JAVA_INT, JAVA_INT)
    private val getInfo = bass.function("BASS_ChannelGetInfo", JAVA_INT, JAVA_INT, ADDRESS)
    private val getLength = bass.function("BASS_ChannelGetLength", JAVA_LONG, JAVA_INT, JAVA_INT)
    private val seconds = bass.function("BASS_ChannelBytes2Seconds", JAVA_DOUBLE, JAVA_INT, JAVA_LONG)
    private val read = bass.function("BASS_ChannelGetData", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT)

    // A stream returned to SPW can outlive the plugin. Keep its native decoder mapped without
    // registering a global BASS plugin or freeing other users' channels on disable.
    private val alac by lazy {
        try {
            SymbolLookup.libraryLookup(resources.resolve("bassalac.dll"), Arena.global())
                .streamFunction("BASS_ALAC_StreamCreateFile")
        } catch (error: IllegalArgumentException) {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法加载 SPW 的 ALAC 解码器", error)
            null
        }
    }

    fun openAlac(path: String, offset: Long, length: Long, flags: Int): Int {
        val create = alac ?: return 0
        return Arena.ofConfined().use { arena ->
            val name = arena.allocateFrom(path, StandardCharsets.UTF_16LE)
            create.invoke(0, name, offset, length, flags or UNICODE) as Int
        }
    }

    /** Reject containers that open but have no known length or cannot deliver PCM. */
    fun probe(file: File, tryAlac: Boolean): AudioInfo? = Arena.ofConfined().use { arena ->
        val name = arena.allocateFrom(file.path, StandardCharsets.UTF_16LE)
        val flags = DECODE or FLOAT or UNICODE
        var stream = open.invoke(0, name, 0L, 0L, flags) as Int
        if (stream == 0 && tryAlac) stream = openAlac(file.path, 0, 0, flags)
        if (stream == 0) return null
        try {
            val length = getLength.invoke(stream, 0) as Long
            if (length <= 0) return null
            val duration = seconds.invoke(stream, length) as Double
            if (!duration.isFinite() || duration <= 0) return null

            // BASS_CHANNELINFO begins with five DWORDs (freq, chans, flags, ctype, origres),
            // followed by two handles and an aligned native pointer.
            val info = arena.allocate(40, 8)
            if (getInfo.invoke(stream, info) as Int == 0) return null
            val rate = info.get(JAVA_INT, 0)
            val type = info.get(JAVA_INT, 12)
            val bits = info.get(JAVA_INT, 16) and 0xffff
            if (rate <= 0 || read.invoke(stream, arena.allocate(8192, 8), 8192) as Int <= 0) return null
            AudioInfo((duration * 1000).roundToLong().coerceAtLeast(1), rate, bits, type)
        } finally {
            free.invoke(stream)
        }
    }

    private val errorCode by lazy { bass.function("BASS_ErrorGetCode", JAVA_INT) }

    fun measure(file: File, preview: (Loudness) -> Unit = {}): Loudness? = Arena.ofConfined().use { arena ->
        val name = arena.allocateFrom(file.path, StandardCharsets.UTF_16LE)
        val flags = DECODE or FLOAT or UNICODE
        var stream = open.invoke(0, name, 0L, 0L, flags) as Int
        if (stream == 0 && file.extension.lowercase() in setOf("m4a", "alac", "mp4")) {
            stream = openAlac(file.path, 0, 0, flags)
        }
        if (stream == 0) return null
        try {
            val info = arena.allocate(40, 8)
            if (getInfo.invoke(stream, info) as Int == 0) return null
            val rate = info.get(JAVA_INT, 0)
            val channels = info.get(JAVA_INT, 4)
            if (rate !in 8000..384000 || channels !in 1..2) return null
            val meter = LoudnessMeter(rate, channels)
            val buffer = arena.allocate(65536, 8)
            // Decode ahead, not in real time. Keep the FIR history intact for the final pass.
            var previewSamples = rate * channels * 6
            val error = errorCode
            while (!Thread.currentThread().isInterrupted) {
                val bytes = read.invoke(stream, buffer, 65536) as Int
                if (bytes == -1 && error.invoke() as Int == 45) return meter.finish() // BASS_ERROR_ENDED
                if (bytes <= 0 || bytes % (channels * 4) != 0) return null
                val samples = bytes / 4
                var i = 0L
                while (i < samples) {
                    meter.add(0, buffer.getAtIndex(JAVA_FLOAT, i++).toDouble())
                    if (channels == 2) meter.add(1, buffer.getAtIndex(JAVA_FLOAT, i++).toDouble())
                }
                if (previewSamples > 0) {
                    previewSamples -= samples
                    if (previewSamples <= 0) meter.snapshot()?.let(preview)
                }
            }
            null
        } finally {
            free.invoke(stream)
        }
    }

    private fun SymbolLookup.streamFunction(name: String) =
        function(name, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_INT)

    private fun SymbolLookup.function(name: String, result: ValueLayout, vararg params: ValueLayout): MethodHandle =
        Linker.nativeLinker().downcallHandle(findOrThrow(name), FunctionDescriptor.of(result, *params))

    private companion object {
        const val UNICODE = Int.MIN_VALUE
        const val FLOAT = 0x100
        const val DECODE = 0x200000
    }
}
