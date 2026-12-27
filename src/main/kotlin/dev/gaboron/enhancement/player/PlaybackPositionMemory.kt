@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** SPW restores the queue itself. Only seek the first local track once it has a usable timeline. */
internal class PlaybackPositionMemory(
    private val config: ConfigHelper,
    starting: Boolean,
    private val warn: (String) -> Unit
) : AutoCloseable {
    private val log = System.getLogger(javaClass.name)
    private val playback = WorkshopApi.playback
    private val progress = PlaybackProgress()
    private val changes = with(progress) { merge(media, state, playing, remote, updates).conflate() }

    // A plugin reload or update in the same SPW process is not a player restart.
    private val session = ProcessHandle.current().run { info().startInstant().map { it.toEpochMilli() }.orElse(pid()) }
    private val started = TimeSource.Monotonic.markNow()
    private var saved = Bookmark(config.get("track_id", ""), config.get("position_ms", 0L))
    private var latest = saved
    private var restore = starting && config.get("session", 0L) != session &&
        saved.id.isNotBlank() && saved.position > 0
    private var awaitingSeek = false
    private var lastWrite = started
    private var writeFailed = false
    @Volatile private var closed = false
    private var currentItem: Any? = null
    private var trackId = ""
    private var pendingItem: Any? = null
    private var lastLookup = started

    private val observer = CoroutineScope(Dispatchers.IO).launch {
        try {
            changes.collect {
                // The monitor publishes the item, duration and player state on separate flows.
                // Let them settle together, and do no polling while playback is idle.
                delay(100)
                observe()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log.log(System.Logger.Level.WARNING, "无法读取播放进度", error)
            if (!closed) warn("无法记住播放位置，请检查「允许读取曲库」权限和椒盐日志。")
        }
    }

    private suspend fun observe() {
        if (progress.remote.value != null) {
            synchronized(this) { restore = false }
            return
        }
        val item = progress.media.value ?: return
        val id = resolveIfNeeded(item) ?: return
        synchronized(this) {
            if (closed || item !== progress.media.value || progress.remote.value != null) return
            if (item !== currentItem) {
                currentItem = item
                trackId = id
                awaitingSeek = false
                if (id != saved.id) restore = false
            }
            record()
        }
    }

    // Workshop queries the library synchronously. Resolve outside the shutdown lock and
    // give a newly loaded library time to provide the ID even if playback stays paused.
    private suspend fun resolveIfNeeded(item: Any): String? {
        if (item === currentItem) return trackId
        val waitForRestore = synchronized(this) {
            awaitingSeek = false
            restore
        }
        val id = if (item === pendingItem) {
            val remaining = RETRY_COOLDOWN - lastLookup.elapsedNow()
            if (remaining.isPositive()) delay(remaining)
            lookupTrack(item)
        } else {
            resolveTrack(item, waitForRestore)
        }
        if (id != null) {
            pendingItem = null
            return id
        }
        if (!closed && item === progress.media.value && progress.remote.value == null) {
            pendingItem = item
            lastLookup = TimeSource.Monotonic.markNow()
        }
        return null
    }

    private suspend fun resolveTrack(item: Any, waitForRestore: Boolean): String? {
        var attempt = 0
        while (true) {
            if (attempt > 0) delay(minOf(250L * attempt, 1000L))
            lookupTrack(item)?.let { return it }
            if (closed || item !== progress.media.value || progress.remote.value != null) return null
            attempt++
            val keepWaiting = waitForRestore && started.elapsedNow() < RESTORE_WINDOW
            if (attempt >= INITIAL_RESOLVE_ATTEMPTS && !keepWaiting) return null
        }
    }

    private fun lookupTrack(item: Any): String? {
        if (closed || item !== progress.media.value || progress.remote.value != null) return null
        return playback.getCurrentMediaItem()?.id?.takeIf { it.isNotBlank() }
    }

    private fun record() {
        when ((progress.state.value as? Enum<*>)?.name) {
            "Ended" -> {
                restore = false
                awaitingSeek = false
                latest = Bookmark.EMPTY
                save()
                return
            }
            "Ready" -> Unit
            else -> return
        }
        val (position, duration) = progress.read()
        if (duration <= 0 || position < 0) return
        if (restore) {
            restore = false
            // Respect an existing seek and never jump on a later manual selection.
            if (position == 0L && saved.position < duration && started.elapsedNow() < RESTORE_WINDOW) {
                playback.seekTo(saved.position)
                awaitingSeek = true
                save(markSession = true)
                return
            }
        }
        // seekTo is queued. A second zero from startup must not erase the saved position.
        if (awaitingSeek && position == 0L) return
        awaitingSeek = false
        latest = if (trackId.isNotBlank() && position in 1 until duration) {
            Bookmark(trackId, position)
        } else {
            Bookmark.EMPTY
        }
        if (progress.playing.value != true || latest.id != saved.id || lastWrite.elapsedNow() >= SAVE_INTERVAL) save()
    }

    private fun save(markSession: Boolean = false) {
        if (!writeFailed && !markSession && latest == saved) return
        if (writeFailed && !closed && lastWrite.elapsedNow() < SAVE_INTERVAL) return
        lastWrite = TimeSource.Monotonic.markNow()
        val written = try {
            config.set("track_id", latest.id)
            config.set("position_ms", latest.position)
            config.set("session", session)
            config.save()
        } catch (error: Exception) {
            log.log(System.Logger.Level.WARNING, "无法保存播放位置", error)
            false
        }
        if (written) saved = latest
        if (!written && !writeFailed && !closed) warn("播放位置保存失败，请检查插件配置目录是否可写。")
        writeFailed = !written
    }

    fun forget() = stop(clear = true)

    override fun close() = stop(clear = false)

    @Synchronized
    private fun stop(clear: Boolean) {
        if (closed) return
        closed = true
        observer.cancel()
        if (clear) {
            latest = Bookmark.EMPTY
        } else if (!restore && trackId.isNotBlank() && currentItem === progress.media.value && progress.remote.value == null) {
            // Capture a last seek even when its notification is queued. If SPW has already
            // released the audio engine, keep the last valid sample instead.
            record()
        }
        save()
    }

    private data class Bookmark(val id: String, val position: Long) {
        companion object {
            val EMPTY = Bookmark("", 0)
        }
    }

    private companion object {
        val SAVE_INTERVAL = 5.seconds
        val RESTORE_WINDOW = 30.seconds
        val RETRY_COOLDOWN = 1.seconds
        const val INITIAL_RESOLVE_ATTEMPTS = 5
    }
}
