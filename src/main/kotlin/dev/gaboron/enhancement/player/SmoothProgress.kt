@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package dev.gaboron.enhancement.player

import androidx.compose.runtime.*
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookRegistrar
import dev.gaboron.enhancement.ui.DesktopUi
import dev.gaboron.enhancement.ui.Site
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.math.abs

internal class SmoothProgress(private val speed: () -> Float = PlaybackSpeed()::get) : AutoCloseable {
    private val progress = PlaybackProgress()
    private val handles = mutableListOf<AutoCloseable>()
    private var active by mutableStateOf(true)
    private var display by mutableStateOf<ProgressDisplay?>(null)
    val site = with(DesktopUi(WorkshopApi::class.java, "player.mini")) {
        Site(marked("MiniTimeSeekbar").target(), marked("MiniPlayer").owner().replace('/', '.'))
    }

    // MiniSeekBar reports a fraction to the parent for drawing. The parent has
    // one such setter, separate from the hover preview and the actual seek.
    val setter = site.method.declaringClass.declaredMethods.single {
        it.parameterTypes.toList() == listOf(MutableFloatState::class.java, Float::class.java) &&
            it.returnType == Unit::class.java
    }

    fun install(registrar: HookRegistrar) {
        try {
            handles += registrar.hookMethod(
                setter.declaringClass.name, setter.name, setter.parameterTypes.map { it.name }, 50
            ) {
                before { call ->
                    if (report(call.args[0] as MutableFloatState, call.args[1] as Float)) call.setResult(Unit)
                }
            }
            handles += registrar.afterComposable(
                site.method.declaringClass.name, site.method.name, site.caller, site.parameters, 50
            ) { Animate() }
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** Return true only when a native write would interrupt an already moving bar. */
    fun report(output: MutableFloatState, fraction: Float): Boolean {
        if (!active) return false
        val bar = display?.takeIf { it.output === output }
            ?: ProgressDisplay(output).also { display = it }
        return bar.report(fraction)
    }

    @Composable
    fun Animate() {
        if (!active) return
        DisposableEffect(this) { onDispose { restore() } }
        val bar = display ?: return
        val playing by progress.playing.collectAsState()
        val state by progress.state.collectAsState()
        val track by progress.media.collectAsState()
        val running = playing == true && (state as? Enum<*>)?.name == "Ready" && track != null
        LaunchedEffect(bar, running, track) {
            if (running) bar.follow(track)
        }
    }

    private fun restore() {
        display?.restore()
        display = null
    }

    override fun close() {
        active = false
        restore()
        for (handle in handles.asReversed()) {
            runCatching { handle.close() }.onFailure {
                System.getLogger(javaClass.name).log(System.Logger.Level.WARNING, "无法移除进度条 Hook", it)
            }
        }
        handles.clear()
    }

    private inner class ProgressDisplay(val output: MutableFloatState) {
        private var native by mutableFloatStateOf(output.floatValue)
        private var track: Any? = null
        private var duration = 0L
        private var lastFrame: Long? = null

        fun report(fraction: Float): Boolean {
            val (position, length) = progress.read()
            val item = progress.media.value
            // Jitter below 150 ms is small enough to absorb over 400 ms even
            // at half speed. Larger jumps and drag previews take effect immediately.
            val continuous = lastFrame != null && item === track && length == duration &&
                progress.playing.value == true && position in 1 until length &&
                fraction == position.toFloat() / length && abs(output.floatValue - fraction) * length <= 150f
            if (!continuous) lastFrame = null
            track = item
            duration = length
            native = fraction
            return continuous
        }

        suspend fun follow(item: Any?) {
            try {
                snapshotFlow { native }.collectLatest { fraction ->
                    // A zero fraction may already be on screen before the first track loads.
                    if (fraction !in 0f..<1f || (fraction != 0f && item !== track)) return@collectLatest
                    // A drag preview differs from the monitor. Wait for the seek
                    // to land or for a newer fraction to cancel this wait.
                    val (position, length) = progress.updates.map(progress::read).first { (ms, length) ->
                        length > 0 && fraction == ms.toFloat() / length
                    }
                    val rate = try {
                        speed()
                    } catch (_: ReflectiveOperationException) {
                        // The player can be released before the last progress event.
                        0f
                    }
                    advance(position, length, rate)
                }
            } finally {
                lastFrame = null
            }
        }

        private suspend fun advance(position: Long, length: Long, rate: Float) {
            if (!rate.isFinite() || rate <= 0f) {
                lastFrame = null
                restore()
                return
            }
            // Carry the frame time across ticks. On resume the monitor may still
            // contain the sample from before the pause, so continue where we stopped.
            val fraction = native
            val origin = output.floatValue * length
            val correction = if (lastFrame == null) 0f else position - origin
            val start = lastFrame ?: withFrameNanos { it }
            do {
                val now = withFrameNanos { it }
                if (!active || display !== this || progress.playing.value != true) return
                if (native != fraction && lastFrame == null) return
                lastFrame = now
                val elapsed = (now - start) / 1_000_000f
                // Allow a little scheduling slack, then stop if the one-second tick never arrives.
                val ms = origin + elapsed.coerceAtMost(MAX_PREDICTION_MS) * rate +
                    correction * (elapsed / 400f).coerceAtMost(1f)
                output.floatValue = (ms / length).coerceIn(0f, 1f)
            } while (elapsed < MAX_PREDICTION_MS && ms < length)
            lastFrame = null
        }

        fun restore() {
            output.floatValue = native
        }
    }

    private companion object {
        const val MAX_PREDICTION_MS = 1250f
    }
}
