package dev.gaboron.enhancement.player
internal typealias PlayerLyrics = io.github.gaboron.spwhooks.lyrics.PlayerLyrics
internal typealias TimedLyricLine = io.github.gaboron.spwhooks.lyrics.TimedLyricLine

/** Resolve the lyric line active at [timeMs], returning null during intros, interludes, or blank cues. */
internal fun findLyricAt(lines: List<TimedLyricLine>, timeMs: Long): String? {
    if (timeMs < 0L || lines.isEmpty()) return null
    val latestStart = lines.lastOrNull { it.startTime <= timeMs }?.startTime ?: return null
    var bestStart = Long.MIN_VALUE
    var bestText = ""
    for (line in lines) {
        if (line.startTime > timeMs) break
        // Unterminated lines (endTime <= startTime) end when a later cue begins.
        val active = if (line.endTime > line.startTime) {
            timeMs < line.endTime
        } else {
            line.startTime == latestStart
        }
        if (active && (line.startTime > bestStart || (line.startTime == bestStart && bestText.isEmpty() && line.text.isNotEmpty()))) {
            bestStart = line.startTime
            bestText = line.text
        }
    }
    return bestText.takeIf { it.isNotEmpty() }
}
