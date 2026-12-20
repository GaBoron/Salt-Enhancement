package dev.gaboron.enhancement.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge

internal data class BarLyric(val trackId: String, val text: String, val subtitle: String)

// Scope the subscriptions to the collapsed labels. A host binding failure must
// leave SPW's original text in place instead of interrupting the composition.
@Composable
internal fun currentBarLyric(documents: () -> StateFlow<*>): BarLyric? = produceState<BarLyric?>(null, documents) {
    fun failed(error: Throwable) {
        value = null
        System.getLogger(BarLyric::class.java.name).log(System.Logger.Level.WARNING, "无法读取播放条歌词", error)
    }
    try {
        val media = PlayerLyrics.media()
        // Resolving the controller before a song is loaded would start the audio service.
        media.first { it != null }
        val content = documents()
        val line = PlayerLyrics.currentLine()
        merge(media, content, line).conflate().collect {
            val item = media.value
            val text = item?.let { PlayerLyrics.currentText(it, content.value, line.value) }
            value = if (text == null) null else {
                val subtitle = listOf(PlayerLyrics.title(item), PlayerLyrics.artist(item))
                    .filter(String::isNotBlank).joinToString(" - ")
                BarLyric(PlayerLyrics.trackId(item), text, subtitle)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        failed(failure)
    } catch (failure: LinkageError) {
        failed(failure)
    }
}.value

// Compose can display different text while preserving the original string, font,
// layout constraints and input handlers. Leave substitutions from other callers alone.
internal class BarTextSubstitution {
    private var applied: String? = null
    val active get() = applied != null

    fun show(config: SemanticsConfiguration?, text: String?) {
        val existing = config?.getOrNull(SemanticsProperties.TextSubstitution)?.text
        if (existing != null && existing != applied) return forget()
        if (text == null) {
            if (existing != null) config.getOrNull(SemanticsActions.ClearTextSubstitution)?.action?.invoke()
            return forget()
        }
        if (config == null || existing == text) return
        val set = config.getOrNull(SemanticsActions.SetTextSubstitution)?.action ?: return
        val show = config.getOrNull(SemanticsActions.ShowTextSubstitution)?.action ?: return
        if (set(AnnotatedString(text)) && show(true)) applied = text
    }

    fun forget() {
        applied = null
    }
}
