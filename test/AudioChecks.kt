package dev.gaboron.enhancement.audio

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.io.File
import java.lang.reflect.Method
import java.net.JarURLConnection
import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val host = AudioBindings(WorkshopApi::class.java.classLoader)
    checkWorkshop(host)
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

// Run the installed Workshop resolver and transformer against copies of the class bytes.
private fun checkWorkshop(host: AudioBindings) {
    val api = WorkshopApi::class.java
    val connection = api.getResource("WorkshopApi.class")!!.openConnection() as JarURLConnection
    connection.useCaches = false
    val types = connection.jarFile.use { jar ->
        jar.entries().asSequence().map { it.name }
            .filter { it.startsWith("com/xuncorp/voxzen/workshop/hooks/") && it.endsWith(".class") && '$' !in it }
            .map { api.classLoader.loadClass(it.removeSuffix(".class").replace('/', '.')) }.toList()
    }
    val lookup = types.flatMap { it.declaredMethods.toList() }.single {
        it.parameterTypes.toList() == listOf(String::class.java, String::class.java, List::class.java)
    }
    val resolver = lookup.declaringClass.fields.single { it.type == lookup.declaringClass }.get(null)
    val transformer = types.flatMap { it.constructors.toList() }.single {
        it.parameterTypes.toList() == listOf(Method::class.java)
    }
    val transform = transformer.declaringClass.methods.single { it.returnType == ByteArray::class.java }
    for (method in listOf(host.extensions, host.tag, host.read, host.stream)) {
        val type = method.declaringClass
        lookup.invoke(resolver, type.name, method.name, method.parameterTypes.map { it.name })
        val bytes = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
        val result = transform.invoke(transformer.newInstance(method), type.name, bytes) as ByteArray
        check("WorkshopHookBridge" in result.toString(Charsets.ISO_8859_1)) { "Hook failed for $method" }
    }
    println("Workshop resolved and transformed the audio hooks")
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
    val info = checkNotNull(decoder.probe(wave, false))
    check(info.bits == 24 && info.sampleRate == 44100 && info.durationMs == 2000L)
    val tag = host.track(wave, info, null)
    check(tag.javaClass.getMethod("getTitle").invoke(tag) == "音频 24")
    check(tag.javaClass.getMethod("getDuration").invoke(tag) == 2000L)
    val mp2 = sample("track.mp2", "-c:a", "mp2")
    check(checkNotNull(decoder.probe(mp2, false)).durationMs in 1950..2050)
    val lossless = sample("music.alac", "-c:a", "alac", "-f", "mp4")
    check(checkNotNull(decoder.probe(lossless, true)).durationMs == 2000L)
    val audio = sample("music.m4s", "-c:a", "aac", "-movflags", "+frag_keyframe", "-f", "mp4")
    check(audio.isAudioOnlyMp4())
    val video = sample("video.mp4", "-f", "lavfi", "-i", "color=s=64x64:r=2:d=2", "-c:v", "mpeg4", "-c:a", "aac")
    check(!video.isAudioOnlyMp4())
    val broken = root.resolve("truncated.mp4").apply { writeBytes(audio.inputStream().use { it.readNBytes(10) }) }
    check(!broken.isAudioOnlyMp4() && decoder.probe(broken, true) == null)
    println("Checked decode, fallback metadata, audio-only filtering and malformed input")
}
