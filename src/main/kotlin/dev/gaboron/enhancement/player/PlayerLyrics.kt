package dev.gaboron.enhancement.player

internal typealias PlayerLyrics = io.github.gaboron.spwhooks.lyrics.PlayerLyrics
internal typealias TimedLyricLine = io.github.gaboron.spwhooks.lyrics.TimedLyricLine

/** PlayerLyrics supplies a stable list ordered by start time, including simultaneous cues. */
internal class LyricTimeline(val lines: List<TimedLyricLine>) {
    // An older line may outlast any number of shorter, newer lines.
    private val latestEnd = LongArray(lines.size)

    init {
        var end = Long.MIN_VALUE
        for (i in lines.indices) {
            end = maxOf(end, lines[i].endTime)
            latestEnd[i] = end
        }
    }

    fun hasEndAfter(index: Int, timeMs: Long) = latestEnd[index] > timeMs

    fun lastStarted(timeMs: Long): Int {
        var low = 0
        var high = lines.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startTime <= timeMs) low = mid + 1 else high = mid
        }
        return low - 1
    }
}

/** Resolve the lyric line active at [timeMs], returning null during intros, interludes, or blank cues. */
internal fun findLyricAt(timeline: LyricTimeline, timeMs: Long): String? {
    if (timeMs < 0L) return null
    val last = timeline.lastStarted(timeMs)
    if (last < 0) return null
    val lines = timeline.lines
    val latestStart = lines[last].startTime
    var bestStart = Long.MIN_VALUE
    var bestText: String? = null
    for (i in last downTo 0) {
        val line = lines[i]
        if (line.startTime < bestStart) break
        if (line.startTime < latestStart && !timeline.hasEndAfter(i, timeMs)) break
        val active = if (line.endTime > line.startTime) {
            timeMs < line.endTime
        } else {
            line.startTime == latestStart
        }
        // In reverse order, earlier non-blank ties win. A blank still masks older cues.
        if (active && (bestText == null || line.text.isNotEmpty())) {
            bestStart = line.startTime
            bestText = line.text
        }
    }
    return bestText?.takeIf { it.isNotEmpty() }
}
