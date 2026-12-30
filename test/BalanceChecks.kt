package dev.gaboron.enhancement.audio

import io.github.gaboron.spwhooks.audio.ReplayGainBindings.Source
import java.awt.EventQueue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

internal fun checkBalance(file: File) {
    check(BalanceLevel.parse("off") == null && BalanceLevel.parse("unknown") == null)
    check(Loudness(-25.0, -1.5).gain(BalanceLevel.Strong) == 0.5f)
    check(Loudness(-60.0, -50.0).gain(BalanceLevel.Strong) == 12f)
    check(Loudness(-8.0, 0.0).gain(BalanceLevel.Medium) == -6f)

    val meter = LoudnessMeter(48000, 2)
    repeat(48000) {
        meter.add(0, 0.0)
        meter.add(1, 0.0)
    }
    check(meter.finish() == null)
    // Stereo 1 kHz at -20 dBFS per channel, followed by a passage below the relative gate.
    repeat(48000 * 6) { i ->
        val x = (if (i < 48000 * 3) 0.1 else 0.001) * sin(2 * PI * i / 48)
        meter.add(0, x)
        meter.add(1, x)
    }
    val stereo = checkNotNull(meter.finish())
    check(abs(stereo.integrated + 20.46) < 0.15) { stereo }
    val overs = LoudnessMeter(48000, 1)
    repeat(48000) { overs.add(0, sin(PI * it / 2 + PI / 4)) }
    check(checkNotNull(overs.finish()).truePeak > -0.5)

    checkPeakContinuity()

    val first = Source(Any(), Any(), file.path)
    val second = first.copy(media = Any())
    val current = AtomicReference<Source?>()
    val started = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    val restored = CountDownLatch(1)
    val submissions = LinkedBlockingQueue<Pair<Source, Float>>()
    val scans = AtomicInteger()
    BalanceSession(current::get, { track, db -> submissions.offer(track to db) }, restored::countDown) { _, _ ->
        if (scans.incrementAndGet() == 1) {
            started.countDown()
            try {
                CountDownLatch(1).await(5, SECONDS)
            } catch (_: InterruptedException) {
                cancelled.countDown()
            }
            null
        } else Loudness(-20.0, -15.0)
    }.use { session ->
        session.refresh(BalanceLevel.Medium)
        EventQueue.invokeAndWait {}
        check(scans.get() == 0)
        current.set(first)
        session.refresh()
        check(started.await(5, SECONDS))
        current.set(second)
        session.refresh()
        check(cancelled.await(5, SECONDS))
        check(submissions.poll(5, SECONDS) == second to 6f)
        session.refresh(BalanceLevel.Weak)
        check(submissions.poll(5, SECONDS) == second to 1f)
        session.refresh(BalanceLevel.Strong)
        check(submissions.poll(5, SECONDS) == second to 9f)
        check(scans.get() == 2)
    }
    check(restored.await(5, SECONDS))
    println("Checked gating, true peaks, levels, cancellation, cache and restoration")
}

internal fun checkBalanceOrder(loader: ClassLoader) {
    val hooks = io.github.gaboron.spwhooks.SpwHooks(loader)
    val layout = hooks.resolve(io.github.gaboron.spwhooks.SpwHooks.QUEUE)
    val order = BalanceOrder(hooks)
    val media = hooks.resolve(io.github.gaboron.spwhooks.SpwHooks.MEDIA_PATH).declaringClass.constructors.single()
    val entries = listOf("A", "B", "C").mapIndexed { index, path ->
        val song = media.newInstance(path, path, "", "", "", path)
        layout.entry().constructors.single().newInstance(index, song)
    }
    val shuffled = listOf(entries[1], entries[0], entries[2])
    fun snapshot(name: String, index: Int = 0): Any {
        val mode = layout.mode().returnType.enumConstants.single { (it as Enum<*>).name == name }
        return layout.state().constructors.single().newInstance(mode, entries, index, shuffled, 1, true)
    }
    check(order.next(snapshot("CircleEnd"), "A") == "B")
    check(order.next(snapshot("Random"), "A") == "C")
    check(order.next(snapshot("Circle", 2), "C") == "A")
    check(order.next(snapshot("CircleEnd", 2), "C") == null)
    check(order.next(snapshot("RepeatOne"), "A") == null)
    check(order.next(snapshot("Random"), "B") == null)
}

internal fun checkPrefetch(file: File, nextFile: File) {
    val first = Source(Any(), Any(), file.path)
    val second = first.copy(media = Any(), filename = nextFile.path)
    val current = AtomicReference(first)
    val submissions = LinkedBlockingQueue<Pair<Source, Float>>()
    val warm = CountDownLatch(1)
    val finish = CountDownLatch(1)
    val scans = AtomicInteger()
    BalanceSession(current::get, { track, db -> submissions.offer(track to db) }, {},
        { if (it == file.path) nextFile.path else null }
    ) { input, preview ->
        scans.incrementAndGet()
        if (input == file) {
            preview(Loudness(-10.0, -1.0))
            Loudness(-11.0, -1.0)
        } else {
            preview(Loudness(-8.0, -1.0))
            warm.countDown()
            check(finish.await(5, SECONDS))
            Loudness(-9.0, -1.0)
        }
    }.use { session ->
        session.refresh(BalanceLevel.Medium)
        check(submissions.poll(5, SECONDS) == first to -4f)
        check(submissions.poll(5, SECONDS) == first to -3f)
        check(warm.await(5, SECONDS))
        EventQueue.invokeAndWait {}
        check(submissions.isEmpty())
        current.set(second)
        session.refresh()
        check(submissions.poll(5, SECONDS) == second to -6f)
        finish.countDown()
        check(submissions.poll(5, SECONDS) == second to -5f)
        val start = System.nanoTime()
        session.refresh()
        check(submissions.poll(5, SECONDS) == second to -5f)
        println("Cached submission: " + (System.nanoTime() - start) / 1_000_000.0 + " ms")
        check(scans.get() == 2)
    }
}

// Two adjacent full-scale samples peak between samples at the central phase-1 taps.
private fun checkPeakContinuity() {
    val expected = 20 * log10(0.465087890625 + 0.77978515625)
    for (length in listOf(4095, 4096, 4097)) {
        val meter = LoudnessMeter(8000, 1)
        meter.add(0, 0.1) // Open the loudness gate before the last partial step.
        repeat(length - 3) { meter.add(0, 0.0) }
        meter.add(0, 1.0)
        meter.add(0, 1.0)
        val preview = checkNotNull(meter.snapshot())
        check(preview.truePeak == 0.0 && meter.snapshot() == preview)
        if (length == 4096) {
            repeat(512) { meter.add(0, 0.0) }
            check(checkNotNull(meter.snapshot()).truePeak == expected)
        }
        check(checkNotNull(meter.finish()).truePeak == expected)
    }
}
