package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.ParameterizedType

/** SPW keeps the previous song's lyrics available while loading the next document. */
internal object PlayerLyrics {
    private val loader = WorkshopApi::class.java.classLoader
    private val monitor = loader.loadClass("com.xuncorp.voxzen.service.PlaybackMonitor")
    private val controller = loader.loadClass("com.xuncorp.voxzen.service.PlaybackController")
    private val service = controller.methods.single { it.name.substringBefore('$') == "getService" }
    private val lyrics = service.returnType.methods.single { it.name.substringBefore('$') == "getLyricsContent" }
    private val contentType = loader.loadClass("com.xuncorp.voxzen.service.PlaybackLyricsContent")
    private val sourceId = contentType.getMethod("getSourceId")
    private val document = contentType.getMethod("getDocument")

    // SPW renames these getters between builds. Probe with distinct constructor arguments.
    private val itemType = loader.loadClass("com.xuncorp.pisces.PiscesMediaItem")
    private val sample = itemType.constructors.single().newInstance("source", "title", "artist", "", "", "")
    private val mediaId = stringGetter(sample, "source")
    private val mediaTitle by lazy { stringGetter(sample, "title") }
    private val mediaArtist by lazy { stringGetter(sample, "artist") }
    private fun stringGetter(instance: Any, expected: String) = instance.javaClass.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == String::class.java && it.invoke(instance) == expected
    }

    private val empty by lazy {
        val constructor = document.returnType.getConstructor(String::class.java, List::class.java)
        val blank = constructor.newInstance("", emptyList<Any>())
        val plain = constructor.newInstance("text", emptyList<Any>())
        document.returnType.declaredMethods.single {
            it.parameterCount == 0 && it.returnType == Boolean::class.java &&
                it.invoke(blank) == true && it.invoke(plain) == false
        }
    }
    private val lines by lazy {
        document.returnType.declaredMethods.single { it.parameterCount == 0 && it.returnType == List::class.java }
    }
    private val lineType by lazy {
        (lines.genericReturnType as ParameterizedType).actualTypeArguments.single() as Class<*>
    }
    private val sampleLine by lazy {
        lineType.constructors.single().newInstance(1L, 2L, emptyList<Any>(), "translation")
    }
    private fun longGetter(instance: Any, expected: Long) = instance.javaClass.declaredMethods.single {
        it.parameterCount == 0 && it.returnType == Long::class.java && it.invoke(instance) == expected
    }
    private val lineStart by lazy { longGetter(sampleLine, 1L) }
    private val lineEnd by lazy { longGetter(sampleLine, 2L) }
    private val mainText by lazy { stringGetter(sampleLine, "") }

    fun media() = observe("getMediaItem")
    fun currentLine() = observe("getLyricsLine")
    private fun observe(name: String) = monitor.getMethod(name).invoke(monitor.getField("INSTANCE").get(null)) as StateFlow<*>

    // Access the controller only once media is present, so we don't start the audio service.
    fun content() = lyrics.invoke(service.invoke(controller.getField("INSTANCE").get(null))) as StateFlow<*>

    fun trackId(item: Any) = mediaId.invoke(item) as String
    fun title(item: Any) = mediaTitle.invoke(item) as String
    fun artist(item: Any) = mediaArtist.invoke(item) as String

    private fun documentFor(id: String, result: Any?): Any? =
        if (result != null && sourceId.invoke(result) == id) document.invoke(result) else null

    fun isEmpty(id: String, result: Any?): Boolean? =
        documentFor(id, result)?.let { empty.invoke(it) as Boolean }

    fun currentText(item: Any, result: Any?, line: Any?): String? {
        if (line == null) return null
        val loaded = documentFor(trackId(item), result) ?: return null
        // The document and active line are published separately, including on lyrics reload.
        if (line !in lines.invoke(loaded) as List<*>) return null
        return (mainText.invoke(line) as String).trim().takeIf { it.isNotEmpty() }
    }

    fun timedLines(id: String, result: Any?): List<TimedLyricLine> {
        val loaded = documentFor(id, result) ?: return emptyList()
        val items = lines.invoke(loaded) as List<*>
        return items.mapNotNull { item ->
            if (item == null) return@mapNotNull null
            TimedLyricLine(
                startTime = lineStart.invoke(item) as Long,
                endTime = lineEnd.invoke(item) as Long,
                text = (mainText.invoke(item) as String).trim(),
            )
        }.sortedBy { it.startTime }
    }
}

internal data class TimedLyricLine(val startTime: Long, val endTime: Long, val text: String)

/** Resolve the lyric line active at [timeMs], returning null during intros, interludes, or blank cues. */
internal fun findLyricAt(lines: List<TimedLyricLine>, timeMs: Long): String? {
    if (timeMs < 0L || lines.isEmpty()) return null
    val latestStart = lines.lastOrNull { it.startTime <= timeMs }?.startTime ?: return null
    var bestStart = Long.MIN_VALUE
    var bestText = ""
    for (line in lines) {
        if (line.startTime > timeMs) break
        // Unterminated lines (endTime <= startTime) end when a later cue begins.
        val active = if (line.endTime > line.startTime) {
            timeMs < line.endTime
        } else {
            line.startTime == latestStart
        }
        if (active && (line.startTime > bestStart || (line.startTime == bestStart && bestText.isEmpty() && line.text.isNotEmpty()))) {
            bestStart = line.startTime
            bestText = line.text
        }
    }
    return bestText.takeIf { it.isNotEmpty() }
}
