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
    private val queue by lazy { BalanceQueue(WorkshopApi::class.java.classLoader) }
    private val session = BalanceSession(host::current, host::submit, host::restore, { queue.next(it) }) { file, preview ->
        decoder.measure(file, preview)
    }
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
    private val next: (String) -> String? = { null },
    private val measure: (File, (Loudness) -> Unit) -> Loudness?,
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

    private class Scan(val file: File, var owner: Source?) {
        lateinit var task: Future<*>
        var preview: Loudness? = null
        var previewed = false

        fun matches(active: Source) = owner == active || (owner == null && file == File(active.filename))
    }

    private var pending: Scan? = null
    private var failed: Source? = null
    private var applied = false
    @Volatile private var closed = false

    fun refresh(selected: BalanceLevel? = null) = dispatch {
        if (closed) return@dispatch
        if (selected != null) level = selected
        val active = current()
        if (active != failed) failed = null
        val scan = pending
        if (active != null && scan != null && scan.matches(active)) {
            // Promote an in-flight queue scan instead of restarting it on a quick skip.
            scan.owner = active
            scan.preview?.let { applyPreview(scan, it) }
            return@dispatch
        }
        scan?.task?.cancel(true)
        pending = null
        if (active != null && active != failed && level != null) start(File(active.filename), active)
    }

    private fun start(file: File, owner: Source?) {
        if (!file.isAbsolute) return
        val scan = Scan(file, owner)
        pending = scan
        scan.task = worker.submit {
            val result = try {
                read(scan)
            } catch (failure: Exception) {
                if (!Thread.currentThread().isInterrupted) log(failure)
                null
            } catch (failure: LinkageError) {
                log(failure)
                null
            }
            dispatch { complete(scan, result) }
        }
    }

    private fun read(scan: Scan): Loudness? {
        val file = scan.file
        if (!file.isFile) return null
        val key = FileKey(file)
        cache[key]?.let { return it }
        val result = measure(file) { sample ->
            dispatch {
                scan.preview = sample
                applyPreview(scan, sample)
            }
        } ?: return null
        if (Thread.currentThread().isInterrupted || key != FileKey(file)) return null
        cache[key] = result
        return result
    }

    private fun applyPreview(scan: Scan, sample: Loudness) {
        val active = scan.owner ?: return
        if (closed || pending !== scan || current() != active) return
        // An unseen peak may still limit positive gain. Only attenuate early.
        val db = sample.gain(checkNotNull(level))
        if (db < 0 && submit(active, db)) {
            scan.previewed = true
            applied = true
        }
    }

    private fun complete(scan: Scan, result: Loudness?) {
        if (closed || pending !== scan) return
        pending = null
        val active = scan.owner ?: return
        if (current() != active) return
        if (result != null) {
            applied = submit(active, result.gain(checkNotNull(level))) || applied
        } else if (scan.previewed) {
            // Restoring triggers the host callback again. Do not loop on a broken file.
            failed = active
            restore()
            return
        }
        next(active.filename)?.let { start(File(it), null) }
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
