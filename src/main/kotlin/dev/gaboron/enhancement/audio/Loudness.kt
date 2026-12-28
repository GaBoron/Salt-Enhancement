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
    private val blocks = ArrayList<Double>()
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
            if (mean > ABSOLUTE_GATE) blocks.add(mean)
        }
    }

    fun finish(): Loudness? {
        filters.forEach { it.flushPeak() }
        return snapshot()
    }

    fun snapshot(): Loudness? {
        if (blocks.isEmpty()) return null
        val relativeGate = blocks.average() / 10.0
        val power = blocks.filter { it > relativeGate }.average()
        val peak = filters.maxOf { it.peak }
        return Loudness(-0.691 + 10 * log10(power), 20 * log10(peak))
    }

    private companion object {
        val ABSOLUTE_GATE = 10.0.pow((-70.0 + 0.691) / 10)
    }
}

private class Channel(rate: Int) {
    private val shelf = Biquad(rate, 1681.974450955533, 0.7071752369554196, 3.999843853973347)
    private val highPass = Biquad(rate, 38.13547087602444, 0.5003270373238773)
    private val history = DoubleArray(24)
    private var cursor = 0
    var peak = 0.0
        private set

    fun process(x: Double): Double {
        interpolate(x)
        return highPass.filter(shelf.filter(x))
    }

    fun flushPeak() {
        repeat(11) { interpolate(0.0) }
    }

    private fun interpolate(x: Double) {
        peak = max(peak, abs(x))
        history[cursor] = x
        history[cursor + 12] = x
        cursor = (cursor + 1) % 12
        var a = 0.0
        var b = 0.0
        var c = 0.0
        var d = 0.0
        for (i in 0..11) {
            val v = history[cursor + i]
            a += v * phase0[i]
            b += v * phase1[i]
            c += v * phase1[11 - i]
            d += v * phase0[11 - i]
        }
        peak = max(peak, max(max(abs(a), abs(b)), max(abs(c), abs(d))))
    }

    // ITU-R BS.1770-5 Annex 2, four-phase FIR. Phases 2 and 3 are mirrored.
    companion object {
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
