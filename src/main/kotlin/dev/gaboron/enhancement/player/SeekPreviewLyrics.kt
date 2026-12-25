@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Surface
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.lang.reflect.Method
import java.lang.reflect.Modifier as ReflectModifier

internal class SeekPreviewLyrics private constructor(
    val surfaceSite: Site,
    val hoverStateFactory: Method,
    private val timeMsGetter: Method,
    private val formatTime: Method?,
    private val documents: () -> StateFlow<*>,
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)
    private var hoveredTimeMs by mutableStateOf<Long?>(null)

    fun install(registrar: HookRegistrar) {
        try {
            handles += registrar.hookMethod(
                hoverStateFactory.declaringClass.name,
                hoverStateFactory.name,
                hoverStateFactory.parameterTypes.map { it.name },
                50,
            ) {
                after { call ->
                    if (!active || call.throwable != null || call.isOriginalSkipped) return@after
                    recordHoverState(call.result)
                }
            }
            handles += registrar.afterComposable(
                surfaceSite.method.declaringClass.name,
                surfaceSite.method.name,
                surfaceSite.caller,
                surfaceSite.parameters,
                50,
            ) { call ->
                AfterSurface(call.arguments[0] as Modifier)
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    internal fun recordHoverState(state: Any?) {
        hoveredTimeMs = state?.let { timeMsGetter.invoke(it) as Long }
    }

    @Composable
    internal fun AfterSurface(nativeModifier: Modifier) {
        val scope = rememberCoroutineScope()
        val hidden = remember(scope) { HiddenBubbleSurface(scope) }
        val timeMs = if (active) hoveredTimeMs else null
        val lines = if (active && timeMs != null) rememberSeekPreviewLines(documents) else emptyList()
        val lyric = if (timeMs != null) findLyricAt(lines, timeMs) else null
        currentComposer.apply<HiddenBubbleSurface, Any>(hidden) { it.parent = this as? LayoutInfo }
        SideEffect { hidden.setHidden(lyric != null) }
        DisposableEffect(hidden) { onDispose { hidden.restore() } }
        if (lyric == null || timeMs == null) return
        val formattedTime = formatTime(timeMs)
        // Reuse the host Surface's full modifier chain (clip, background, border, Haze blur, cursor).
        Surface(modifier = nativeModifier) {
            Column(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = lyric,
                    color = SaltTheme.colors.text,
                    style = SaltTheme.textStyles.sub,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formattedTime,
                    color = SaltTheme.colors.subText,
                    style = SaltTheme.textStyles.sub.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    private fun formatTime(timeMs: Long): String {
        val formatter = formatTime ?: return formatSeekTime(timeMs)
        val formatted = when (formatter.parameterCount) {
            1 -> formatter.invoke(null, timeMs)
            2 -> formatter.invoke(null, timeMs, false)
            else -> null
        }
        return formatted as? String ?: formatSeekTime(timeMs)
    }

    override fun close() {
        active = false
        hoveredTimeMs = null
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除进度条预览歌词 Hook", it)
            }
        }
        handles.clear()
    }

    companion object {
        fun resolve(
            host: Class<*>,
            documents: () -> StateFlow<*> = { PlayerLyrics.content() },
        ): SeekPreviewLyrics = with(DesktopUi(host, "player.mini")) {
            val popup = marked("MiniTimeHoverPopup").target()
            val popupClass = popup.declaringClass
            val stateType = popup.parameterTypes.first()
            // MiniTimeHoverPopup has a self-recursive recompose call, and SaltUI Surface uses a
            // nonzero default mask. Attach right after the unique Surface call inside the popup's
            // content lambda and pair it with the non-Composable hover-state factory for exact ms.
            val popupContent = marked("MiniTimeHoverPopup.<anonymous>")
            val surfaceCall = popupContent.calls().single {
                it.owner().asInternalName() == "com/moriafly/salt/ui/SurfaceKt" &&
                    it.name().equalsString("Surface")
            }
            val surfaceMethod = surfaceCall.target().also {
                check(ReflectModifier.isStatic(it.modifiers) && it.returnType == Void.TYPE)
            }
            val hoverStateFactory = popupClass.declaredMethods.single {
                ReflectModifier.isStatic(it.modifiers) &&
                    it.returnType == stateType &&
                    it.parameterCount == 6
            }
            val popupTextCalls = runCatching {
                marked("MiniTimeHoverPopup.<anonymous>.<anonymous>").calls()
            }.getOrDefault(emptyList())
            val stateInternal = stateType.name.replace('.', '/')
            val timeMsGetter = popupTextCalls
                .filter { it.owner().asInternalName() == stateInternal && it.type().equalsString("()J") }
                .map { it.target() }
                .distinct()
                .singleOrNull()
                ?.apply { isAccessible = true }
                ?: stateType.declaredMethods.single {
                    it.parameterCount == 0 && it.returnType == Long::class.java
                }.apply { isAccessible = true }
            val formatTime = popupTextCalls
                .singleOrNull {
                    it.type().equalsString("(J)Ljava/lang/String;") ||
                        it.type().equalsString("(JZ)Ljava/lang/String;")
                }
                ?.target()
                ?.apply { isAccessible = true }
            SeekPreviewLyrics(
                surfaceSite = Site(surfaceMethod, popupClass.name),
                hoverStateFactory = hoverStateFactory,
                timeMsGetter = timeMsGetter,
                formatTime = formatTime,
                documents = documents,
            )
        }
    }
}

// Collapse only the host's Surface node while our lyric bubble replaces it, so we don't stack
// duplicate borders or Haze layers inside Popup's content layout.
private class HiddenBubbleSurface(scope: CoroutineScope) {
    private val nodes = PlayerBarNodes()
    private val watch = WatchReplacement {
        scope.launch {
            withFrameNanos { }
            if (shouldHide) apply()
        }
    }
    private val hideModifier = watch.layout { _, _ -> layout(0, 0) {} }
    private var shouldHide = false
    private var target: LayoutInfo? = null
    private var original: Modifier = Modifier
    private var applied: Modifier = Modifier
    var parent: LayoutInfo? = null

    fun setHidden(hide: Boolean) {
        shouldHide = hide
        if (hide) apply() else restore()
    }

    private fun apply(): Unit = with(nodes) {
        val root = parent?.takeIf { it.isAttached } ?: return
        val nativeSurface = root.childrenInfo.firstOrNull() ?: return
        if (target === nativeSurface && nativeSurface.modifier === applied) return
        restore()
        original = nativeSurface.modifier
        applied = hideModifier.then(original)
        target = nativeSurface
        nativeSurface.modifier = applied
    }

    fun restore(): Unit = with(nodes) {
        val previous = target ?: return
        if (previous.isAttached && !previous.isDeactivated && previous.modifier === applied) {
            previous.modifier = original
        }
        target = null
        original = Modifier
        applied = Modifier
    }
}

@Composable
private fun rememberSeekPreviewLines(documents: () -> StateFlow<*>): List<TimedLyricLine> {
    // Seed synchronously from current flows so the first popup frame already displays the lyric.
    val initial = remember(documents) {
        try {
            val item = PlayerLyrics.media().value ?: return@remember emptyList()
            PlayerLyrics.timedLines(PlayerLyrics.trackId(item), documents().value)
        } catch (_: Exception) {
            emptyList()
        } catch (_: LinkageError) {
            emptyList()
        }
    }
    return produceState(initial, documents) {
        fun failed(error: Throwable) {
            value = emptyList()
            System.getLogger(SeekPreviewLyrics::class.java.name).log(
                System.Logger.Level.WARNING, "无法读取进度条预览歌词", error
            )
        }
        try {
            val media = PlayerLyrics.media()
            // Avoid accessing the controller before a track exists, which would start the audio service.
            media.first { it != null }
            val content = documents()
            var cachedId: String? = null
            var cachedDoc: Any? = null
            merge(media, content).conflate().collect {
                val item = media.value
                val doc = content.value
                if (item == null) {
                    cachedId = null
                    cachedDoc = null
                    value = emptyList()
                } else {
                    val id = PlayerLyrics.trackId(item)
                    if (id != cachedId || doc !== cachedDoc) {
                        cachedId = id
                        cachedDoc = doc
                        value = PlayerLyrics.timedLines(id, doc)
                    }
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
}

internal fun formatSeekTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    val seconds = (totalSeconds % 60L).toString().padStart(2, '0')
    val minutes = ((totalSeconds / 60L) % 60L).toString().padStart(2, '0')
    val hours = totalSeconds / 3600L
    return if (hours > 0L) {
        "${hours.toString().padStart(2, '0')}:$minutes:$seconds"
    } else {
        "$minutes:$seconds"
    }
}
