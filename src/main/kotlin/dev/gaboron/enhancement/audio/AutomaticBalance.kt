@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.audio

import com.xuncorp.spw.workshop.api.WorkshopApi
import io.github.gaboron.spwhooks.audio.ReplayGainBindings
import io.github.gaboron.spwhooks.audio.ReplayGainBindings.Source
import java.awt.EventQueue
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class AutomaticBalance : AutoCloseable {
    private val host = ReplayGainBindings(WorkshopApi::class.java.classLoader)
    private val decoder by lazy { BassDecoder(Path.of(System.getProperty("compose.application.resources.dir"))) }
    private val session = BalanceSession(host::current, host::submit, host::restore) { decoder.measure(it) }
    private val hook = host.applied.let { method ->
        WorkshopApi.hookRegistrar.hookMethod(
            method.declaringClass.name, method.name, method.parameterTypes.map { it.name }, 50
        ) {
            after { call ->
                if (call.throwable == null && !call.isOriginalSkipped) session.refresh()
            }
        }
    }

    fun configure(level: BalanceLevel) = session.refresh(level)

    override fun close() {
        session.close()
        runCatching { hook.close() }.onFailure {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除音量平衡 Hook", it)
        }
    }
}

private data class FileKey(val file: File, val size: Long = file.length(), val modified: Long = file.lastModified())

// Keep host access on the playback dispatcher (Swing). Only the worker touches files and the LRU.
internal class BalanceSession(
    private val current: () -> Source?,
    private val submit: (Source, Float) -> Boolean,
    private val restore: () -> Unit,
    private val measure: (File) -> Loudness?,
) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Salt loudness").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }
    private val cache = object : LinkedHashMap<FileKey, Loudness>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FileKey, Loudness>) = size > 256
    }
    private var level: BalanceLevel? = null
    private var pending: Future<*>? = null
    private var source: Source? = null
    private var applied = false
    @Volatile private var closed = false

    fun refresh(selected: BalanceLevel? = null) = dispatch {
        if (closed) return@dispatch
        if (selected != null) level = selected
        val active = current()
        if (active == source && pending?.isDone == false) return@dispatch
        pending?.cancel(true)
        source = active
        if (active == null || level == null) return@dispatch
        val file = File(active.filename)
        if (!file.isAbsolute) return@dispatch
        pending = worker.submit {
            try {
                if (!file.isFile) return@submit
                val key = FileKey(file)
                val result = cache[key] ?: measure(file) ?: return@submit
                if (Thread.currentThread().isInterrupted || key != FileKey(file)) return@submit
                cache[key] = result
                dispatch {
                    if (!closed && source == active && current() == active) {
                        pending = null
                        applied = submit(active, result.gain(checkNotNull(level))) || applied
                    }
                }
            } catch (failure: Exception) {
                if (!Thread.currentThread().isInterrupted) log(failure)
            } catch (failure: LinkageError) {
                log(failure)
            }
        }
    }

    override fun close() {
        closed = true
        worker.shutdownNow()
        dispatch { if (applied) restore() }
    }

    private fun dispatch(action: () -> Unit) = EventQueue.invokeLater {
        try {
            action()
        } catch (failure: Exception) {
            if (!closed || failure !is java.util.concurrent.RejectedExecutionException) log(failure)
        } catch (failure: LinkageError) {
            log(failure)
        }
    }

    private fun log(failure: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法应用音量平衡", failure)
    }
}
