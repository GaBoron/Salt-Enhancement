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
            if (hiddenByUs && !LyricsPanel.visible) LyricsPanel.visible = true
            hiddenByUs = false
            centeredTrack = null
        }

        try {
            merge(media, content, snapshotFlow { LyricsPanel.visible }).collect {
                // Manual toggles take precedence until the track or its lyrics change.
                val visible = LyricsPanel.visible
                if (visible) hiddenByUs = false
                val item = media.value ?: return@collect restore()
                val id = PlayerLyrics.trackId(item)
                val empty = PlayerLyrics.isEmpty(id, content.value) ?: return@collect
                if (!empty) return@collect restore()
                if (centeredTrack == id) return@collect
                centeredTrack = id
                if (visible) {
                    LyricsPanel.visible = false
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

private object LyricsPanel {
    private val config = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.util.AppConfig")
    private val read = config.getMethod("getPlaybackScreenLyricsVisible")
    private val update = config.getMethod("updatePlaybackScreenLyricsVisible", Boolean::class.java)
    private val settings by lazy { config.getField("INSTANCE").get(null) }

    var visible: Boolean
        get() = read.invoke(settings) as Boolean
        set(value) { update.invoke(settings, value) }
}
