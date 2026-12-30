package dev.gaboron.enhancement.audio

import kotlin.math.*

internal enum class BalanceLevel(val target: Double) {
    Strong(-11.0), Medium(-14.0), Weak(-19.0);

    companion object {
        fun parse(value: String) = entries.find { it.name.lowercase() == value }
    }
}

internal data class Loudness(val integrated: Double, val truePeak: Double) {
    // Never force a peak through a limiter to hit the target. Bound boosts for near-silence.
    fun gain(level: BalanceLevel) = minOf(level.target - integrated, -1.0 - truePeak, 12.0).toFloat()
}

/** BS.1770 integrated loudness for mono/stereo. One state per continuous decode. */
internal class LoudnessMeter(rate: Int, channels: Int) {
    private val filters = Array(channels) { Channel(rate) }
    private val step = (rate / 10.0).roundToInt()
    private val ring = DoubleArray(4)
    private var blocks = DoubleArray(128)
    private var blockCount = 0
    private var blockSum = 0.0
    private var steps = 0
    private var frames = 0
    private var energy = 0.0

    fun add(channel: Int, sample: Double) {
        require(sample.isFinite())
        val weighted = filters[channel].process(sample)
        energy += weighted * weighted
        if (channel != filters.lastIndex || ++frames < step) return
        ring[steps++ % 4] = energy
        frames = 0
        energy = 0.0
        // 400 ms blocks with 75% overlap and an absolute gate at -70 LUFS.
        if (steps >= 4) {
            val mean = ring.sum() / (4 * step)
            if (mean > ABSOLUTE_GATE) {
                if (blockCount == blocks.size) blocks = blocks.copyOf(blockCount * 2)
                blocks[blockCount++] = mean
                blockSum += mean
            }
        }
    }

    fun finish(): Loudness? {
        filters.forEach { it.flushPeak() }
        return snapshot()
    }

    fun snapshot(): Loudness? {
        if (blockCount == 0) return null
        val relativeGate = blockSum / blockCount / 10.0
        var sum = 0.0
        var count = 0
        for (i in 0 until blockCount) {
            val mean = blocks[i]
            if (mean > relativeGate) {
                sum += mean
                count++
            }
        }
        val power = sum / count
        val peak = filters.maxOf { it.currentPeak() }
        return Loudness(-0.691 + 10 * log10(power), 20 * log10(peak))
    }

    private companion object {
        val ABSOLUTE_GATE = 10.0.pow((-70.0 + 0.691) / 10)
    }
}

private class Channel(rate: Int) {
    private val shelf = Biquad(rate, 1681.974450955533, 0.7071752369554196, 3.999843853973347)
    private val highPass = Biquad(rate, 38.13547087602444, 0.5003270373238773)
    private val samples = DoubleArray(HISTORY + BATCH)
    private val a = DoubleArray(BATCH)
    private val b = DoubleArray(BATCH)
    private val c = DoubleArray(BATCH)
    private val d = DoubleArray(BATCH)
    private var pending = 0
    private var peak = 0.0

    fun process(x: Double): Double {
        append(x)
        return highPass.filter(shelf.filter(x))
    }

    fun flushPeak() {
        repeat(HISTORY) { append(0.0) }
    }

    fun currentPeak(): Double {
        if (pending > 0) interpolate()
        return peak
    }

    private fun append(x: Double) {
        samples[HISTORY + pending] = x
        if (++pending == BATCH) interpolate()
    }

    // Independent output samples share a tap, allowing SIMD without reordering
    // the additions for any one output. Keep the last 11 inputs across previews.
    private fun interpolate() {
        val size = pending
        // Include history so even a peak spanning two batches is bounded.
        var largest = 0.0
        for (i in 0 until size + HISTORY) {
            val magnitude = abs(samples[i])
            if (magnitude > largest) largest = magnitude
        }
        if (largest * peakBound > peak) {
            peak = max(peak, largest)
            measurePhases(size)
        }
        samples.copyInto(samples, 0, size, size + HISTORY)
        pending = 0
    }

    private fun measurePhases(size: Int) {
        a.fill(0.0, 0, size)
        b.fill(0.0, 0, size)
        c.fill(0.0, 0, size)
        d.fill(0.0, 0, size)
        for (tap in 0..HISTORY) {
            val p0 = phase0[tap]
            val p1 = phase1[tap]
            val p2 = phase1[HISTORY - tap]
            val p3 = phase0[HISTORY - tap]
            for (i in 0 until size) {
                val x = samples[tap + i]
                a[i] += x * p0
                b[i] += x * p1
                c[i] += x * p2
                d[i] += x * p3
            }
        }
        for (i in 0 until size) {
            val candidate = max(max(abs(a[i]), abs(b[i])), max(abs(c[i]), abs(d[i])))
            if (candidate > peak) peak = candidate
        }
    }

    // ITU-R BS.1770-5 Annex 2, four-phase FIR. Phases 2 and 3 are mirrored.
    companion object {
        const val HISTORY = 11
        const val BATCH = 256
        val phase0 = doubleArrayOf(
            0.001708984375, 0.010986328125, -0.0196533203125, 0.033203125,
            -0.0594482421875, 0.1373291015625, 0.97216796875, -0.102294921875,
            0.047607421875, -0.026611328125, 0.014892578125, -0.00830078125
        )
        val phase1 = doubleArrayOf(
            -0.0291748046875, 0.029296875, -0.0517578125, 0.089111328125,
            -0.16650390625, 0.465087890625, 0.77978515625, -0.2003173828125,
            0.1015625, -0.0582275390625, 0.0330810546875, -0.0189208984375
        )
        // Triangle inequality with headroom for rounding over the 12 taps.
        val peakBound = max(phase0.sumOf { abs(it) }, phase1.sumOf { abs(it) }) * 1.001
    }
}

// Bilinear transform of the two K-weighting stages at the decoder's sample rate.
private class Biquad(rate: Int, frequency: Double, q: Double, gain: Double? = null) {
    private val k = tan(PI * frequency / rate)
    private val denominator = 1 + k / q + k * k
    private val a1 = 2 * (k * k - 1) / denominator
    private val a2 = (1 - k / q + k * k) / denominator
    private val high = 10.0.pow((gain ?: 0.0) / 20)
    private val middle = high.pow(0.4996667741545416)
    private val b0 = if (gain == null) 1.0 else (high + middle * k / q + k * k) / denominator
    private val b1 = if (gain == null) -2.0 else 2 * (k * k - high) / denominator
    private val b2 = if (gain == null) 1.0 else (high - middle * k / q + k * k) / denominator
    private var z1 = 0.0
    private var z2 = 0.0

    fun filter(x: Double): Double {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}
