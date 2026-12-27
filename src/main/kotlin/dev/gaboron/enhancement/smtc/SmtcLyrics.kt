@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.smtc

import com.sun.jna.WString
import com.xuncorp.spw.workshop.api.WorkshopApi
import dev.gaboron.enhancement.player.PlaybackProgress
import dev.gaboron.enhancement.player.PlayerLyrics
import dev.gaboron.enhancement.player.TimedLyricLine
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
private const val NEXT_LINE_LEAD_MS = 500L

/**
 * Resolve the lyric text shown on SMTC at [timeMs]:
 * - Return null while paused, before timing begins, or when no lyrics exist.
 * - While a non-blank line is actively playing, show it without pre-emption.
 *   Lines without an end timestamp (endTime <= startTime) are bounded by the next cue
 *   or [UNTERMINATED_HOLD_MS], whichever comes first.
 * - Outside active lines, advance to the next non-blank line up to [NEXT_LINE_LEAD_MS] early.
 * - Otherwise keep the most recently finished non-blank line for [POST_LINE_HOLD_MS]
 *   after its end (capped at [UNTERMINATED_HOLD_MS] from start for start-only lines).
 */
internal fun resolveSmtcLyric(lines: List<TimedLyricLine>, timeMs: Long, playing: Boolean): String? {
    if (!playing || timeMs < 0L || lines.isEmpty()) return null

    var activeStart = Long.MIN_VALUE
    var activeText = ""
    for (index in lines.indices) {
        val line = lines[index]
        if (line.startTime > timeMs) break
        if (line.text.isEmpty()) continue
        val endTime = effectiveEndTime(lines, index)
        if (timeMs < endTime &&
            (line.startTime > activeStart || (line.startTime == activeStart && activeText.isEmpty()))
        ) {
            activeStart = line.startTime
            activeText = line.text
        }
    }
    if (activeText.isNotEmpty()) return activeText

    val next = lines.firstOrNull { it.startTime > timeMs && it.text.isNotEmpty() }
    if (next != null && next.startTime - timeMs <= NEXT_LINE_LEAD_MS) {
        return next.text
    }

    var holdEnd = Long.MIN_VALUE
    var holdStart = Long.MIN_VALUE
    var holdText = ""
    for (index in lines.indices) {
        val line = lines[index]
        if (line.startTime > timeMs) break
        if (line.text.isEmpty()) continue
        val limit = holdUntil(lines, index)
        if (timeMs < limit &&
            (limit > holdEnd || (limit == holdEnd && line.startTime > holdStart))
        ) {
            holdEnd = limit
            holdStart = line.startTime
            holdText = line.text
        }
    }
    return holdText.takeIf { it.isNotEmpty() }
}

private fun nextLaterStart(lines: List<TimedLyricLine>, index: Int): Long? {
    val start = lines[index].startTime
    for (i in index + 1 until lines.size) {
        if (lines[i].startTime > start) return lines[i].startTime
    }
    return null
}

private fun effectiveEndTime(lines: List<TimedLyricLine>, index: Int): Long {
    val line = lines[index]
    if (line.endTime > line.startTime) return line.endTime
    val maxEnd = line.startTime + UNTERMINATED_HOLD_MS
    val nextStart = nextLaterStart(lines, index)
    return if (nextStart != null) minOf(nextStart, maxEnd) else maxEnd
}

private fun holdUntil(lines: List<TimedLyricLine>, index: Int): Long {
    val line = lines[index]
    if (line.endTime > line.startTime) return line.endTime + POST_LINE_HOLD_MS
    val maxHold = line.startTime + UNTERMINATED_HOLD_MS
    val nextStart = nextLaterStart(lines, index)
    return if (nextStart != null && nextStart < maxHold) {
        minOf(nextStart + POST_LINE_HOLD_MS, maxHold)
    } else {
        maxHold
    }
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
                var lines: List<TimedLyricLine> = emptyList()
                var lastSong: String? = null
                var lastText: String? = null
                var initialized = false
                merge(media, content, clock, isPlaying, refresh).conflate().collect {
                    val forced = forceRefresh.getAndSet(false)
                    val item = media.value
                    val document = content.value
                    if (item !== lastItem || document !== lastDocument) {
                        lines = item?.let { PlayerLyrics.timedLines(PlayerLyrics.trackId(it), document) }.orEmpty()
                        lastItem = item
                        lastDocument = document
                    }
                    val song = item?.let(PlayerLyrics::title)
                    val timeMs = (clock.value as? Long) ?: -1L
                    val active = isPlaying.value == true
                    val text = if (item != null) resolveSmtcLyric(lines, timeMs, active) else null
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
