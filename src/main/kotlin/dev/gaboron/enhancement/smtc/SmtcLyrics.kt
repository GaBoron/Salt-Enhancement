@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.smtc

import com.sun.jna.WString
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.player.PlayerLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class SmtcLyrics(
    private val warn: (String) -> Unit,
    private val mediaItems: () -> StateFlow<*> = PlayerLyrics::media,
    private val documents: () -> StateFlow<*> = PlayerLyrics::content,
    onMetadata: (() -> Unit) -> AutoCloseable = ::observeMetadata
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private val scope = CoroutineScope(Dispatchers.Main)
    private val display = SmtcDisplay { failure -> scope.launch { failed(failure) } }
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val hook = onMetadata { refresh.tryEmit(Unit) }

    init {
        scope.launch {
            try {
                val media = mediaItems()
                media.first { it != null }
                val content = documents()
                val line = PlayerLyrics.currentLine()
                merge(media, content, line, refresh).conflate().collect {
                    val item = media.value
                    val text = item?.let { PlayerLyrics.currentText(it, content.value, line.value) }
                    display.show(item?.let(PlayerLyrics::title), text)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed(failure)
            } catch (failure: LinkageError) {
                failed(failure)
            }
        }
    }

    private fun failed(failure: Throwable) {
        log.log(System.Logger.Level.WARNING, "无法显示 SMTC 歌词", failure)
        close()
        warn("无法显示 SMTC 歌词，请检查插件与当前 SPW 版本是否兼容。")
    }

    @Synchronized
    override fun close() {
        if (!scope.isActive) return
        scope.cancel()
        runCatching { hook.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法移除 SMTC 歌词 Hook", it)
        }
        runCatching { display.close() }.onFailure {
            log.log(System.Logger.Level.WARNING, "无法还原 SMTC 歌曲信息", it)
        }
    }
}

private val manager = WorkshopApi::class.java.classLoader.loadClass("com.xuncorp.voxzen.service.JmtcManager")

// Workshop cannot hook a suspend function. Observe its synchronous JMTC executor task.
internal val mediaUpdate = manager.declaredMethods.single {
    it.name.substringBefore('$') == "updateMediaProperties" && it.returnType == Void.TYPE
}

// A late cover or tag refresh replaces the metadata, even when the current line hasn't changed.
private fun observeMetadata(refresh: () -> Unit): AutoCloseable {
    val parameters = mediaUpdate.parameterTypes.map { it.name }
    return WorkshopApi.hookRegistrar.hookMethod(manager.name, mediaUpdate.name, parameters, 50) {
        after { call ->
            if (call.throwable == null && !call.isOriginalSkipped) refresh()
        }
    }
}

/** Use the host's JMTC thread and session. Replacing all media properties would reload cover art on every line. */
private class SmtcDisplay(private val failed: (Throwable) -> Unit) : AutoCloseable {
    private val instance = manager.getField("INSTANCE").get(null)
    private val submit = manager.getDeclaredMethod("submitTask", Function1::class.java).apply {
        check(trySetAccessible())
    }
    private val adapterType = manager.classLoader.loadClass("io.github.selemba1000.windows.SMTCAdapter")
    private val title = adapterType.getMethod("getMusicTitle")
    private val artist = adapterType.getMethod("getMusicArtist")
    private val albumArtist = adapterType.getMethod("getMusicAlbumArtist")
    private val setTitle = adapterType.getMethod("setMusicTitle", WString::class.java)
    private val setArtist = adapterType.getMethod("setMusicArtist", WString::class.java)
    private val setAlbumArtist = adapterType.getMethod("setMusicAlbumArtist", WString::class.java)
    private val update = adapterType.getMethod("update")
    @Volatile private var closed = false

    private data class Fields(val title: String, val artist: String, val albumArtist: String) {
        fun withLyric(lyric: String): Fields {
            val subtitle = listOf(title, artist.ifBlank { albumArtist }).filter(String::isNotBlank).joinToString(" - ")
            // Windows Quick Settings can prefer AlbumArtist over Artist for the second line.
            return Fields(lyric, subtitle, subtitle)
        }
    }

    private data class Applied(val original: Fields, val displayed: Fields)

    // Accessed only on the JMTC executor.
    private var applied: Applied? = null
    private var adapterField: java.lang.reflect.Field? = null

    fun show(song: String?, lyric: String?) {
        val task: (Any) -> Unit = { session ->
            // A slow cover load can leave queued lines behind when the switch is turned off.
            val text = lyric.takeUnless { closed }
            if (text != null || applied != null) {
                try {
                    val field = adapterField ?: session.javaClass.declaredFields.single { it.type == adapterType }.also {
                        check(it.trySetAccessible())
                        adapterField = it
                    }
                    render(field.get(session), song, text)
                } catch (failure: Exception) {
                    if (closed) throw failure // Let SPW log a failed restore on its executor.
                    failed(failure)
                }
            }
        }
        submit.invoke(instance, task)
    }

    private fun render(adapter: Any, song: String?, lyric: String?) {
        val current = Fields(
            title.invoke(adapter)?.toString().orEmpty(),
            artist.invoke(adapter)?.toString().orEmpty(),
            albumArtist.invoke(adapter)?.toString().orEmpty()
        )
        // Restore only metadata we still own. SPW may already have published the next song.
        val original = applied?.takeIf { it.displayed == current }?.original ?: current
        val target = if (lyric != null && song == original.title) original.withLyric(lyric) else original
        if (current != target) {
            if (current.title != target.title) setTitle.invoke(adapter, WString(target.title))
            if (current.artist != target.artist) setArtist.invoke(adapter, WString(target.artist))
            if (current.albumArtist != target.albumArtist) setAlbumArtist.invoke(adapter, WString(target.albumArtist))
            update.invoke(adapter)
        }
        applied = if (target != original) Applied(original, target) else null
    }

    override fun close() {
        closed = true
        show(null, null)
    }
}
