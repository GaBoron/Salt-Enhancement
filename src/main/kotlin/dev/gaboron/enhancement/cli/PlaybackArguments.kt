package dev.gaboron.enhancement.cli

import kotlin.math.roundToLong

private val clock = Regex("""([+-]?)(?:([0-9]{1,8}):)?([0-9]{1,9})(?:\.([0-9]{1,3}))?""")
private val percent = Regex("[0-9]{1,3}%")
private val level = Regex("[+-]?[0-9]{1,3}%?")
private val rate = Regex("""[0-9](?:\.[0-9]{1,2})?""")

internal fun seekTarget(input: String, position: Long, duration: Long): Long {
    val target = if (percent.matches(input)) {
        val value = input.dropLast(1).toInt()
        if (value > 100) invalid("进度百分比应在 0–100 之间。")
        (duration * (value / 100.0)).roundToLong()
    } else {
        val (sign, minutes, seconds, fraction) = clock.matchEntire(input)?.destructured
            ?: invalid("请指定秒数、分:秒或百分比，例如 90、1:30、+5、-10、50%。")
        if (minutes.isNotEmpty() && (seconds.length != 2 || seconds.toInt() > 59)) invalid("分:秒中的秒应为 00–59。")
        val ms = (minutes.toLongOrNull() ?: 0) * 60000 + seconds.toLong() * 1000 + fraction.padEnd(3, '0').toLong()
        when (sign) {
            "+" -> position + ms
            "-" -> position - ms
            else -> ms
        }
    }
    if (duration <= 0 || position < 0) throw CliFailure("当前没有可跳转的播放进度。")
    return target.coerceIn(0, duration)
}

internal fun volumeTarget(input: String, volume: Float): Float {
    if (!level.matches(input)) invalid("请指定 0–100 的整数音量或带符号的增减值。")
    val amount = input.removeSuffix("%").toInt()
    if (amount !in -100..100) invalid("音量或增减幅度不能超过 100。")
    val current = if (input.first() == '+' || input.first() == '-') volume else 0f
    return (current + amount / 100f).coerceIn(0f, 1f)
}

internal fun speedTarget(input: String): Float {
    if (!rate.matches(input) || input.toFloat() !in 0.5f..4f) invalid("倍速应在 0.5–4 之间，最多两位小数。")
    return input.toFloat()
}
