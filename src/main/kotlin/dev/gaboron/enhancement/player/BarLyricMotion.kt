package dev.gaboron.enhancement.player

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Keep the last painted line, including SPW's typography and the current marquee
// position. Only the title is composited, so the subtitle and hit targets stay put.
internal class BarLyricMotion(
    private val scope: CoroutineScope,
    private val frame: GraphicsLayer
) {
    private val fade = Paint()
    private var outgoing: ImageBitmap? = null
    private var animation: Job? = null
    private var progress by mutableFloatStateOf(1f)
    private var recording by mutableStateOf(false)
    private var painted = false

    fun change(previous: BarLyric?, next: BarLyric?) {
        if (next == null || previous?.timeline !== next.timeline) {
            clear()
            recording = next != null
            return
        }
        if (previous.text == next.text || !painted) return
        // During a rapid seek, replace a barely visible incoming line in place.
        if (progress < 0.5f) return
        animation?.cancel()
        // Freeze the visible strip before the marquee reuses its child layer
        // for the next line. The snapshot also preserves an interrupted transition.
        animation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            outgoing = frame.toImageBitmap()
            progress = 0f
            animate(0f, 1f, animationSpec = tween(210)) { value, _ -> progress = value }
            outgoing = null
        }
    }

    fun clear() {
        animation?.cancel()
        animation = null
        outgoing = null
        progress = 1f
        recording = false
        painted = false
    }

    fun wrap(content: Modifier, available: () -> Int): Modifier = Modifier.drawWithContent {
        val width = available()
        if (!recording || width <= 0 || size.height < 1f) {
            drawContent()
            return@drawWithContent
        }
        val fraction = progress
        frame.record(IntSize(width, size.height.roundToInt())) {
            val old = outgoing
            if (old == null || fraction == 1f) {
                this@drawWithContent.drawContent()
            } else clipRect {
                val travel = size.height * 0.72f
                drawImage(old, Offset(0f, -travel * fraction), alpha = 1f - fraction)
                fade.alpha = fraction
                drawContext.canvas.withSaveLayer(Rect(Offset.Zero, size), fade) {
                    translate(top = travel * (1f - fraction)) {
                        this@drawWithContent.drawContent()
                    }
                }
            }
        }
        painted = true
        drawLayer(frame)
    }.then(content)
}
