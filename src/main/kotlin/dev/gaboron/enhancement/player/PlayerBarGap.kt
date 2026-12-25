@file:OptIn(
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
)

package dev.gaboron.enhancement.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.lang.invoke.MethodType
import java.lang.reflect.Method

internal class PlayerBarGap private constructor(
    val site: Site,
    private val navigator: CompositionLocal<Any>,
    private val sheet: Method,
    private val toggle: Method,
    private val capsule: Pair<CompositionLocal<Any>, Method>?,
    internal val expandedTime: Site?,
    private val uiArtist: Method?,
) : AutoCloseable {
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)
    var clickToOpen by mutableStateOf(true)
    var showProgress by mutableStateOf(false)
    var marquee by mutableStateOf(false)
    private val progress by lazy {
        try {
            PlaybackProgress()
        } catch (failure: Exception) {
            warnProgressUnavailable(failure)
            null
        } catch (failure: LinkageError) {
            warnProgressUnavailable(failure)
            null
        }
    }

    fun install(registrar: HookRegistrar) {
        try {
            handles += registrar.replaceComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
            ) { TrailingContent(it.arguments) }
            if (expandedTime != null) {
                handles += registrar.afterComposable(
                    expandedTime.method.declaringClass.name,
                    expandedTime.method.name,
                    expandedTime.caller,
                    expandedTime.parameters,
                    50
                ) { ExpandedArtist() }
            }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    @Composable
    internal fun ExpandedArtist() {
        val source = progress ?: return
        val track by source.media.collectAsState()
        val scope = rememberCoroutineScope()
        val hiddenRow = remember(scope) { HiddenTimeRow(scope) }
        val item = track
        val artist = if (active && showProgress && item != null) {
            PlayerLyrics.artist(item).ifBlank { localizedArtist(item) }
        } else null
        // afterComposable runs right after MiniTimeText inside Expand's Column.
        currentComposer.apply<HiddenTimeRow, Any>(hiddenRow) { it.column = this as? LayoutInfo }
        SideEffect { hiddenRow.setHidden(artist != null) }
        DisposableEffect(hiddenRow) { onDispose { hiddenRow.restore() } }
        if (artist != null) {
            Text(
                text = artist,
                modifier = if (marquee) Modifier.playerBarMarquee() else Modifier,
                color = SaltTheme.colors.subText,
                style = SaltTheme.textStyles.sub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    @Composable
    private fun localizedArtist(item: Any): String =
        uiArtist?.invoke(null, item, currentComposer, 0) as? String ?: ""

    @Composable
    @Suppress("UNCHECKED_CAST")
    internal fun TrailingContent(args: List<Any?>) {
        val modifier = args[1] as Modifier
        if (!active || (!clickToOpen && !showProgress)) {
            Menu(args[0], modifier)
            return
        }
        val current = navigator.current
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            val gap = Modifier.weight(1f).fillMaxHeight().let { base ->
                if (clickToOpen) {
                    base.clickable(interactionSource = null, indication = null, onClickLabel = "打开播放页") {
                        if (active && clickToOpen) toggle.invoke(null, sheet.invoke(current), current)
                    }
                } else {
                    base
                }
            }
            val alignment = if (showProgress) progressAlignment() else Alignment.CenterEnd
            Box(gap, contentAlignment = alignment) {
                if (showProgress) ProgressLabel(args[0] as () -> Float)
            }
            // Leave the buttons and end padding at their natural width. The menu's own
            // weighted spacer shrinks to zero, so only its former space handles clicks.
            Menu(args[0], Modifier.width(IntrinsicSize.Max))
        }
    }

    @Composable
    private fun progressAlignment(): Alignment {
        val (local, active) = capsule ?: return Alignment.CenterEnd
        return if (active.invoke(local.current) == true) Alignment.Center else Alignment.CenterEnd
    }

    @Composable
    private fun ProgressLabel(controlsAlpha: () -> Float) {
        val source = progress ?: return
        val track by source.media.collectAsState()
        if (track == null) return
        val text by remember(source) {
            source.updates.map { readBarProgress(source, it) }.distinctUntilChanged()
        }.collectAsState(remember(source) { readBarProgress(source, source.updates.value) })
        val label = text ?: return
        val style = SaltTheme.textStyles.sub.copy(fontFeatureSettings = "tnum")
        Text(
            text = label,
            modifier = Modifier
                .graphicsLayer { alpha = controlsAlpha() }
                .layout { measurable, constraints ->
                    // Hide cleanly when the bar narrows instead of wrapping or crowding the buttons.
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
                    )
                    if (placeable.width <= constraints.maxWidth) {
                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                    } else {
                        layout(0, 0) {}
                    }
                }
                .padding(horizontal = 8.dp),
            color = SaltTheme.colors.subText,
            style = style,
            maxLines = 1,
            softWrap = false,
        )
    }

    @Composable
    private fun Menu(alpha: Any?, modifier: Modifier) {
        site.method.invoke(null, alpha, modifier, currentComposer, 0, 0)
    }

    private fun warnProgressUnavailable(error: Throwable) {
        System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法读取播放进度", error)
    }

    override fun close() {
        active = false
        clickToOpen = false
        showProgress = false
        marquee = false
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除播放条 Hook", it)
            }
        }
        handles.clear()
    }

    companion object {
        fun resolve(host: Class<*>): PlayerBarGap {
            val menuSite = playerBarMenu(host)
            val navigation = host.classLoader.loadClass("com.xuncorp.voxzen.ui.navigation.Navigator")
            val sheet = navigation.getMethod("getPlayerSheetState")
            val signature = MethodType.methodType(Unit::class.java, sheet.returnType, navigation).descriptorString()
            // Use the cover's native action, including its no-current-track check.
            return with(DesktopUi(host)) {
                val surface = marked("surface.MainSurfaceContent")
                val toggle = methods.single { method ->
                    method.owner() == surface.owner() && method.methodType().equalsString(signature) &&
                        method.calls().any { it.name().equalsString("expandPlayer") }
                }.target()
                val local = surface.calls().single { it.name().equalsString("getLocalNavigator") }.target()
                @Suppress("UNCHECKED_CAST")
                val artistMethod = resolveUiArtist(host)
                PlayerBarGap(
                    menuSite,
                    local.invoke(null) as CompositionLocal<Any>,
                    sheet,
                    toggle,
                    resolveCapsule(host),
                    resolveExpandedTime(host),
                    artistMethod,
                )
            }
        }

        private fun resolveExpandedTime(host: Class<*>): Site? = try {
            playerBarExpandedTime(host)
        } catch (failure: Exception) {
            warnExpandedUnavailable(failure)
            null
        } catch (failure: LinkageError) {
            warnExpandedUnavailable(failure)
            null
        }

        private fun resolveUiArtist(host: Class<*>): Method? = try {
            val itemType = host.classLoader.loadClass("com.xuncorp.pisces.PiscesMediaItem")
            host.classLoader.loadClass("com.xuncorp.voxzen.util.PiscesUtilKt")
                .getMethod("getUiArtist", itemType, Composer::class.java, Int::class.java)
        } catch (_: ReflectiveOperationException) {
            null
        }

        private fun warnExpandedUnavailable(error: Throwable) {
            System.getLogger(PlayerBarGap::class.java.name).log(
                System.Logger.Level.WARNING, "无法解析播放页左侧进度文字入口，展开时保持宿主默认显示", error
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun resolveCapsule(host: Class<*>): Pair<CompositionLocal<Any>, Method>? = try {
            with(DesktopUi(host, "player.mini")) {
                val local = marked("MiniPlayerCoverItem").calls().single {
                    it.owner().asInternalName().startsWith("com/xuncorp/voxzen/ui/player/mini/") &&
                        it.type().equalsString("()Landroidx/compose/runtime/ProvidableCompositionLocal;")
                }.target().invoke(null) as CompositionLocal<Any>
                val geometry = marked("rememberMiniPlayerCapsuleGeometry").target().returnType
                val active = geometry.declaredMethods.single {
                    it.parameterCount == 0 && it.returnType == Boolean::class.java
                }
                local to active
            }
        } catch (failure: Exception) {
            warnCapsuleUnavailable(failure)
            null
        } catch (failure: LinkageError) {
            warnCapsuleUnavailable(failure)
            null
        }

        private fun warnCapsuleUnavailable(error: Throwable) {
            System.getLogger(PlayerBarGap::class.java.name).log(
                System.Logger.Level.WARNING, "无法读取迷你播放条胶囊状态，进度将默认右对齐", error
            )
        }
    }
}

internal fun playerBarMenu(host: Class<*>): Site = with(DesktopUi(host, "player.mini")) {
    val menu = marked("PlatformMiniPlayerTrailingContent").target()
    val parameters = listOf(
        Function0::class.java, Modifier::class.java, Composer::class.java, Int::class.java, Int::class.java
    )
    check(menu.parameterTypes.toList() == parameters && menu.returnType == Void.TYPE)
    Site(menu, marked("MiniPlayer").owner().replace('/', '.'))
}

internal fun playerBarExpandedTime(host: Class<*>): Site = with(DesktopUi(host, "player.mini")) {
    val timeText = marked("MiniTimeText").target().also {
        check(java.lang.reflect.Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE)
        check(it.parameterTypes.toList() == listOf(Modifier::class.java, Composer::class.java, Int::class.java, Int::class.java))
    }
    val coverOwner = marked("MiniPlayerCoverItem").owner().replace('/', '.')
    Site(timeText, coverOwner)
}

private fun readBarProgress(source: PlaybackProgress, sample: Any?): String? {
    if (sample == null) return null
    val (position, duration) = source.read(sample)
    return formatBarProgress(position, duration)
}

internal fun formatBarProgress(positionMs: Long, durationMs: Long): String? {
    if (durationMs <= 0L || positionMs < 0L) return null
    val clamped = positionMs.coerceAtMost(durationMs)
    val showHours = durationMs >= 3_600_000L
    return "${formatBarClock(clamped, showHours)} / ${formatBarClock(durationMs, showHours)}"
}

private fun formatBarClock(ms: Long, showHours: Boolean): String {
    val totalSeconds = ms / 1000L
    val seconds = (totalSeconds % 60L).toString().padStart(2, '0')
    val minutes = ((totalSeconds / 60L) % 60L).toString().padStart(2, '0')
    if (!showHours) return "$minutes:$seconds"
    val hours = (totalSeconds / 3600L).toString().padStart(2, '0')
    return "$hours:$minutes:$seconds"
}

// Collapse MiniTimeText's entire Row so position/duration updates can never leak through,
// while our own Text(artist) renders in Expand's Column right beneath it.
// Using afterComposable avoids Workshop's nonzero default-mask restriction on replaceComposable.
private class HiddenTimeRow(scope: kotlinx.coroutines.CoroutineScope) {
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
    var column: LayoutInfo? = null

    fun setHidden(hide: Boolean) {
        shouldHide = hide
        if (hide) apply() else restore()
    }

    private fun apply(): Unit = with(nodes) {
        val parent = column?.takeIf { it.isAttached } ?: return
        val items = parent.childrenInfo
        // SPW 1.21+ wraps MiniTimeText inside MiniPlayerTrackInfo's AnimatedContent slot
        // ([MiniTimeText Row, artist Text]); earlier builds placed it directly in the Column
        // ([title, Spacer(2.dp), MiniTimeText Row, artist Text]).
        val row = when {
            items.size >= 3 && items[1].modifier == Modifier.height(2.dp) -> items[2]
            items.size >= 2 && items.last().hasText ->
                items[items.lastIndex - 1].takeIf { !it.hasText && it.childrenInfo.isNotEmpty() }
            else -> null
        } ?: return
        if (target === row && row.modifier === applied) return
        restore()
        original = row.modifier
        applied = hideModifier.then(original)
        target = row
        row.modifier = applied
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
