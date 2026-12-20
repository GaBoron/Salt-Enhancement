package dev.gaboron.enhancement.player

import androidx.compose.runtime.snapshotFlow
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

internal class AutoCenterCover(
    private val warn: (String) -> Unit,
    private val mediaItems: () -> StateFlow<*> = { PlayerLyrics.media() },
    private val documents: () -> StateFlow<*> = { PlayerLyrics.content() }
) : AutoCloseable {
    private var observer: Job? = null

    fun configure(enabled: Boolean) {
        if (!enabled) return close()
        if (observer?.isActive == true) return
        val previous = observer
        observer = CoroutineScope(Dispatchers.Main).launch {
            try {
                // A quick off/on must finish restoring the old layout before reading it again.
                previous?.join()
                val media = mediaItems()
                // Resolving the controller instance too early would start SPW's audio service.
                media.first { it != null }
                follow(media, documents())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed(failure)
            } catch (failure: LinkageError) {
                failed(failure)
            }
        }
    }

    private suspend fun follow(media: StateFlow<*>, content: StateFlow<*>) {
        var hiddenByUs = false
        var centeredTrack: String? = null
        fun restore() {
            if (hiddenByUs && !PlayerLyrics.visible) PlayerLyrics.visible = true
            hiddenByUs = false
            centeredTrack = null
        }

        try {
            merge(media, content, snapshotFlow { PlayerLyrics.visible }).collect {
                // Manual toggles take precedence until the track or its lyrics change.
                val visible = PlayerLyrics.visible
                if (visible) hiddenByUs = false
                val item = media.value ?: return@collect restore()
                val id = PlayerLyrics.trackId(item)
                val empty = PlayerLyrics.isEmpty(id, content.value) ?: return@collect
                if (!empty) return@collect restore()
                if (centeredTrack == id) return@collect
                centeredTrack = id
                if (visible) {
                    PlayerLyrics.visible = false
                    hiddenByUs = true
                }
            }
        } finally {
            restore()
        }
    }

    private fun failed(failure: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法自动居中封面", failure)
        warn("无法自动居中封面，请检查插件与当前 SPW 版本是否兼容。")
    }

    override fun close() {
        observer?.cancel()
    }
}

/** Follow the same song-specific document as SPW's player menu, including untimed text. */
private object PlayerLyrics {
    private val loader = WorkshopApi::class.java.classLoader
    private val monitor = loader.loadClass("com.xuncorp.voxzen.service.PlaybackMonitor")
    private val controller = loader.loadClass("com.xuncorp.voxzen.service.PlaybackController")
    private val service = controller.methods.single { it.name.substringBefore('$') == "getService" }
    private val lyrics = service.returnType.methods.single { it.name.substringBefore('$') == "getLyricsContent" }
    private val contentType = loader.loadClass("com.xuncorp.voxzen.service.PlaybackLyricsContent")
    private val sourceId = contentType.getMethod("getSourceId")
    private val document = contentType.getMethod("getDocument")
    private val config = loader.loadClass("com.xuncorp.voxzen.util.AppConfig")
    private val read = config.getMethod("getPlaybackScreenLyricsVisible")
    private val update = config.getMethod("updatePlaybackScreenLyricsVisible", Boolean::class.java)
    private val settings by lazy { config.getField("INSTANCE").get(null) }

    // These getters are renamed between SPW builds. Identify them by their behavior.
    private val mediaId = run {
        val item = loader.loadClass("com.xuncorp.pisces.PiscesMediaItem")
        val sample = item.constructors.single().newInstance("source", "", "", "", "", "")
        item.declaredMethods.single {
            it.parameterCount == 0 && it.returnType == String::class.java && it.invoke(sample) == "source"
        }
    }
    private val empty = run {
        val constructor = document.returnType.getConstructor(String::class.java, List::class.java)
        val blank = constructor.newInstance("", emptyList<Any>())
        val plain = constructor.newInstance("text", emptyList<Any>())
        document.returnType.declaredMethods.single {
            it.parameterCount == 0 && it.returnType == Boolean::class.java &&
                it.invoke(blank) == true && it.invoke(plain) == false
        }
    }

    fun media() = monitor.getMethod("getMediaItem").invoke(monitor.getField("INSTANCE").get(null)) as StateFlow<*>

    fun content() = lyrics.invoke(service.invoke(controller.getField("INSTANCE").get(null))) as StateFlow<*>

    var visible: Boolean
        get() = read.invoke(settings) as Boolean
        set(value) { update.invoke(settings, value) }

    fun trackId(item: Any) = mediaId.invoke(item) as String

    // SPW keeps the previous document while loading the next song.
    fun isEmpty(id: String, result: Any?): Boolean? {
        if (result == null || sourceId.invoke(result) != id) return null
        return empty.invoke(document.invoke(result)) as Boolean
    }
}
