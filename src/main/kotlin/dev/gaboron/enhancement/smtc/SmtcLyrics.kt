@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.smtc

import com.sun.jna.WString
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.player.PlaybackProgress
import dev.gaboron.enhancement.player.PlayerLyrics
import dev.gaboron.enhancement.player.LyricTimeline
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
import java.util.concurrent.atomic.AtomicBoolean

private const val POST_LINE_HOLD_MS = 1_500L
private const val UNTERMINATED_HOLD_MS = 5_000L

/**
 * Resolve the lyric text shown on SMTC at [timeMs]:
 * - Return null while paused, before timing begins, or when no lyrics exist.
 * - While a non-blank line is actively playing, show it.
 *   Lines without an end timestamp (endTime <= startTime) are bounded by the next cue
 *   or [UNTERMINATED_HOLD_MS], whichever comes first.
 * - Otherwise keep the most recently finished non-blank line for [POST_LINE_HOLD_MS]
 *   after its end (capped at [UNTERMINATED_HOLD_MS] from start for start-only lines).
 */
internal fun resolveSmtcLyric(timeline: LyricTimeline, timeMs: Long, playing: Boolean): String? {
    if (!playing || timeMs < 0L) return null
    val last = timeline.lastStarted(timeMs)
    if (last < 0) return null
    val lines = timeline.lines
    var groupStart = lines[last].startTime
    var nextStart = lines.getOrNull(last + 1)?.startTime ?: Long.MAX_VALUE
    var activeText: String? = null
    var holdEnd = Long.MIN_VALUE
    var holdStart = Long.MIN_VALUE
    var holdText: String? = null
    for (i in last downTo 0) {
        val line = lines[i]
        if (line.startTime < groupStart) {
            if (activeText != null) return activeText
            nextStart = groupStart
            groupStart = line.startTime
        }
        // Both explicit ends and start-only holds must have expired before we stop.
        if (groupStart <= timeMs - UNTERMINATED_HOLD_MS &&
            !timeline.hasEndAfter(i, timeMs - POST_LINE_HOLD_MS)
        ) break
        if (line.text.isEmpty()) continue
        val timed = line.endTime > line.startTime
        val cap = line.startTime + UNTERMINATED_HOLD_MS
        val end = if (timed) line.endTime else minOf(nextStart, cap)
        if (timeMs < end) {
            activeText = line.text
            continue
        }
        val limit = when {
            timed -> end + POST_LINE_HOLD_MS
            nextStart < cap -> minOf(nextStart + POST_LINE_HOLD_MS, cap)
            else -> cap
        }
        // Reverse traversal preserves the first row at identical start and hold times.
        if (timeMs < limit && (limit > holdEnd || (limit == holdEnd && line.startTime >= holdStart))) {
            holdEnd = limit
            holdStart = line.startTime
            holdText = line.text
        }
    }
    return activeText ?: holdText
}

internal class SmtcLyrics(
    private val warn: (String) -> Unit,
    private val mediaItems: () -> StateFlow<*> = PlayerLyrics::media,
    private val documents: () -> StateFlow<*> = PlayerLyrics::content,
    private val lyricsTime: () -> StateFlow<*> = PlayerLyrics::lyricsTime,
    private val playing: () -> StateFlow<*> = { PlaybackProgress().playing },
    onMetadata: (() -> Unit) -> AutoCloseable = ::observeMetadata
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private val scope = CoroutineScope(Dispatchers.Main)
    private val display = SmtcDisplay { failure -> scope.launch { failed(failure) } }
    private val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val forceRefresh = AtomicBoolean(false)
    private val hook = onMetadata {
        forceRefresh.set(true)
        refresh.tryEmit(Unit)
    }

    init {
        scope.launch {
            try {
                val media = mediaItems()
                media.first { it != null }
                val content = documents()
                val clock = lyricsTime()
                val isPlaying = playing()
                var lastItem: Any? = null
                var lastDocument: Any? = null
                var timeline = LyricTimeline(emptyList())
                var lastSong: String? = null
                var lastText: String? = null
                var initialized = false
                merge(media, content, clock, isPlaying, refresh).conflate().collect {
                    val forced = forceRefresh.getAndSet(false)
                    val item = media.value
                    val document = content.value
                    if (item !== lastItem || document !== lastDocument) {
                        val lines = item?.let { PlayerLyrics.timedLines(PlayerLyrics.trackId(it), document) }
                        timeline = LyricTimeline(lines.orEmpty())
                        lastItem = item
                        lastDocument = document
                    }
                    val song = item?.let(PlayerLyrics::title)
                    val timeMs = (clock.value as? Long) ?: -1L
                    val active = isPlaying.value == true
                    val text = if (item != null) resolveSmtcLyric(timeline, timeMs, active) else null
                    if (forced || !initialized || song != lastSong || text != lastText) {
                        initialized = true
                        lastSong = song
                        lastText = text
                        display.show(song, text)
                    }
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

private val manager = io.github.gaboron.spwhooks.playback.MediaSession.manager(WorkshopApi::class.java.classLoader)
internal val mediaUpdate = io.github.gaboron.spwhooks.playback.MediaSession.metadata(manager)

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
private class SmtcDisplay(private val failed: (Throwable) -> Unit) : io.github.gaboron.spwhooks.playback.MediaDisplay(manager), AutoCloseable {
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

    fun show(song: String?, lyric: String?) {
        val task: (Any) -> Unit = { session ->
            // A slow cover load can leave queued lines behind when the switch is turned off.
            val text = lyric.takeUnless { closed }
            if (text != null || applied != null) {
                try {
                    render(adapter(session), song, text)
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
