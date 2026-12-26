package dev.gaboron.enhancement.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge

internal data class BarLyric(val timeline: BarTimeline, val text: String)

// Use the host lyric clock, including its offset. Never carry display history across seeks.
internal class BarTimeline(item: Any, document: Any?) {
    private val lines = PlayerLyrics.timedLines(PlayerLyrics.trackId(item), document)
    private val lastStart = lines.lastOrNull { it.text.isNotEmpty() }?.startTime
    val subtitle = listOf(PlayerLyrics.title(item), PlayerLyrics.artist(item))
        .filter(String::isNotBlank).joinToString(" - ")

    fun at(time: Long): BarLyric? {
        if (time < 0 || lastStart == null) return null
        val text = findLyricAt(lines, time)
            ?: if (time < lastStart) {
                lines.lastOrNull { it.startTime <= time && it.text.isNotEmpty() }?.text
            } else null
        return text?.let { BarLyric(this, it) }
    }
}

@Composable
internal fun currentBarLyric(documents: () -> StateFlow<*>): BarLyric? = produceState<BarLyric?>(null, documents) {
    var retryMillis = 250L
    while (true) {
        val failure = try {
            val media = PlayerLyrics.media()
            // Resolving the controller before a song is loaded would start the audio service.
            media.first { it != null }
            val content = documents()
            val clock = PlayerLyrics.lyricsTime()
            var lastItem: Any? = null
            var lastDocument: Any? = null
            var timeline: BarTimeline? = null
            merge(media, content, clock).conflate().collect {
                val item = media.value
                val document = content.value
                if (item !== lastItem || document !== lastDocument) {
                    timeline = item?.let { BarTimeline(it, document) }
                    lastItem = item
                    lastDocument = document
                }
                value = timeline?.at(clock.value as Long)
                retryMillis = 250L
            }
            break
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            error
        } catch (error: LinkageError) {
            error
        }
        value = null
        System.getLogger(BarLyric::class.java.name).log(System.Logger.Level.WARNING, "无法读取播放条歌词", failure)
        delay(retryMillis)
        retryMillis = minOf(10_000L, retryMillis * 2)
    }
}.value

// Compose can display different text while preserving the original string, font,
// layout constraints and input handlers. Leave substitutions from other callers alone.
internal class BarTextSubstitution {
    private var applied: String? = null
    val active get() = applied != null

    fun show(config: SemanticsConfiguration?, text: String?) {
        if (config == null) return
        val existing = config.getOrNull(SemanticsProperties.TextSubstitution)?.text
        if (existing != applied) forget()
        if (existing != null && !active) return
        try {
            if (text == null) {
                if (active && config.getOrNull(SemanticsActions.ClearTextSubstitution)?.action?.invoke() == true) {
                    forget()
                }
                return
            }
            val show = config.getOrNull(SemanticsActions.ShowTextSubstitution)?.action ?: return
            if (existing == text && config.getOrNull(SemanticsProperties.IsShowingTextSubstitution) == true) return
            if (existing != text) {
                val set = config.getOrNull(SemanticsActions.SetTextSubstitution)?.action ?: return
                if (!set(AnnotatedString(text))) return
                // Show can fail independently. Retain ownership for retry or disposal.
                applied = text
            }
            show(true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法替换播放条文字", error)
        }
    }

    fun forget() {
        applied = null
    }
}
