package dev.gaboron.enhancement.audio

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.ui.WorkshopUi
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val host = AudioBindings(WorkshopApi::class.java.classLoader)
    val balance = io.github.gaboron.spwhooks.audio.ReplayGainBindings(WorkshopApi::class.java.classLoader)
    checkBalanceOrder(WorkshopApi::class.java.classLoader)
    WorkshopUi.checkMethods(host.extensions, host.tag, host.stream, balance.applied)
    println("Workshop resolved and transformed the audio hooks")
    val standard = listOf("mp3", "cda", "wma")
    check(AudioFormats(false, false).extend(standard) === standard)
    val music = AudioFormats(true, false)
    val extended = music.extend(standard)
    check(extended.count { it == "wma" } == 1 && "mp2" in extended && "mp4" !in extended)
    check("dsf" !in extended && "dff" !in extended && "cda" in extended)
    check(AudioFormats(false, true).extensions == setOf("mp4", "m4s"))

    val resources = Path.of(System.getProperty("compose.application.resources.dir"))
    val bass = Native.load(resources.resolve("bass.dll").toString(), TestBass::class.java)
    check(bass.BASS_Init(0, 44100, 0, null, null)) // No output device in this test JVM.
    try {
        val root = Files.createTempDirectory("salt-audio-").toFile()
        println("Generated audio fixtures: $root")
        checkSamples(root, host, BassDecoder(resources))
    } finally {
        check(bass.BASS_Free())
    }
}

private interface TestBass : Library {
    fun BASS_Init(device: Int, frequency: Int, flags: Int, window: Pointer?, clsid: Pointer?): Boolean
    fun BASS_Free(): Boolean
}

private fun checkSamples(root: File, host: AudioBindings, decoder: BassDecoder) {
    fun sample(name: String, vararg options: String): File {
        val file = root.resolve(name)
        val process = ProcessBuilder(
            "ffmpeg", "-nostdin", "-n", "-v", "error", "-f", "lavfi", "-i", "sine=duration=2",
            *options, file.path
        ).inheritIO().start()
        check(process.waitFor() == 0) { "Failed to generate $name" }
        return file
    }

    val wave = sample("音频 24.WAVE", "-c:a", "pcm_s24le", "-f", "wav")
    val loudness = checkNotNull(decoder.measure(wave))
    println("Measured 440 Hz mono: $loudness")
    check(kotlin.math.abs(loudness.integrated + 21.8) < 0.15)
    check(kotlin.math.abs(loudness.truePeak + 18.1) < 0.2)
    checkBalance(wave)
    val longTrack = sample("long.mp3", "-af", "aloop=loop=89:size=88200,volume=4", "-ac", "2")
    val start = System.nanoTime()
    var previewMs = -1L
    val measured = checkNotNull(decoder.measure(longTrack) {
        previewMs = (System.nanoTime() - start) / 1_000_000
        check(it.gain(BalanceLevel.Medium) < 0)
    })
    val elapsed = (System.nanoTime() - start) / 1_000_000
    check(previewMs in 0..elapsed && measured.gain(BalanceLevel.Medium) < 0)
    println("180s stereo MP3: preview=$previewMs ms, complete=$elapsed ms")
    checkPrefetch(wave, longTrack)
    val info = checkNotNull(decoder.probe(wave, false))
    check(info.bits == 24 && info.sampleRate == 44100 && info.durationMs == 2000L)
    val tag = host.track(wave, info, null)
    check(tag.javaClass.getMethod("getTitle").invoke(tag) == "音频 24")
    check(tag.javaClass.getMethod("getDuration").invoke(tag) == 2000L)
    val scan = host.scan(wave, info, null)
    val scanTag = scan.javaClass.getMethod("getTag").invoke(scan)
    check(scanTag.javaClass.getMethod("getTitle").invoke(scanTag) == "音频 24")
    check(scan.javaClass.getMethod("getFileNameFallback").invoke(scan) == true)
    val mp2 = sample("track.mp2", "-c:a", "mp2")
    check(checkNotNull(decoder.probe(mp2, false)).durationMs in 1950..2050)
    val lossless = sample("music.alac", "-c:a", "alac", "-f", "mp4")
    check(checkNotNull(decoder.probe(lossless, true)).durationMs == 2000L)
    val audio = sample("music.m4s", "-c:a", "aac", "-movflags", "+frag_keyframe", "-f", "mp4")
    check(audio.isAudioOnlyMp4())
    checkMp4Boundaries(root, audio)
    val video = sample("video.mp4", "-f", "lavfi", "-i", "color=s=64x64:r=2:d=2", "-c:v", "mpeg4", "-c:a", "aac")
    check(!video.isAudioOnlyMp4())
    val broken = root.resolve("truncated.mp4").apply { writeBytes(audio.inputStream().use { it.readNBytes(10) }) }
    check(!broken.isAudioOnlyMp4() && decoder.probe(broken, true) == null)
    println("Checked decode, fallback metadata, audio-only filtering and malformed input")
}

private fun checkMp4Boundaries(root: File, audio: File) {
    val file = root.resolve("boxes.mp4")
    fun writeBoxes(length: Long) {
        DataOutputStream(file.outputStream()).use { out ->
            out.writeInt(1)
            out.writeBytes("free")
            out.writeLong(length)
            out.write(ByteArray(16_384))
            audio.inputStream().use { it.copyTo(out) }
        }
    }
    writeBoxes(16L + 16_384)
    check(file.isAudioOnlyMp4())
    file.appendBytes(byteArrayOf(0, 0, 0, 1)) // Incomplete trailing header after a valid track.
    check(!file.isAudioOnlyMp4())
    file.appendBytes("free".toByteArray()) // Missing extended size.
    check(!file.isAudioOnlyMp4())
    writeBoxes(15)
    check(!file.isAudioOnlyMp4())
    writeBoxes(Long.MAX_VALUE)
    check(!file.isAudioOnlyMp4())
}
