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

    val first = Source(Any(), Any(), file.path)
    val second = first.copy(media = Any())
    val current = AtomicReference<Source?>()
    val started = CountDownLatch(1)
    val cancelled = CountDownLatch(1)
    val restored = CountDownLatch(1)
    val submissions = LinkedBlockingQueue<Pair<Source, Float>>()
    val scans = AtomicInteger()
    BalanceSession(current::get, { track, db -> submissions.offer(track to db) }, restored::countDown) {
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
