@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.runtime.InternalComposeApi::class,
)

package dev.gaboron.enhancement.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import io.github.gaboron.spwhooks.compose.LayoutNodes

internal enum class QueueAddVariant(val label: String) {
    AfterCurrent("添加到下一首播放"),
    AtQueueEnd("添加到播放队列末尾"),
}

@Composable
internal fun TrackHoverQueueSiblingOverlay(
    trackKey: Any,
    layoutKey: Any?,
    onAddAfterCurrent: () -> Unit,
    onAddToEnd: () -> Unit,
) {
    var rowHovered by remember(trackKey) { mutableStateOf(false) }
    var rowHeightPx by remember(layoutKey) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val attachment = remember { RowHoverAttachment() }
    currentComposer.apply<RowHoverAttachment, Any>(attachment) { it.innerBox = this as? LayoutInfo }
    SideEffect {
        attachment.onHoverChanged = { rowHovered = it }
        if (rowHeightPx > 0) attachment.attach(rowHeightPx)
    }
    DisposableEffect(attachment) {
        onDispose { attachment.restore() }
    }

    val sizeModifier = if (rowHeightPx > 0) {
        Modifier.fillMaxWidth().height(with(density) { rowHeightPx.toDp() })
    } else {
        Modifier.fillMaxWidth()
    }

    // Pointer-transparent container: never adds a full-row PointerInputModifierNode inside Inner Box,
    // so SPW's right-click menu, row clicks, and drag handlers behind Column work unobstructed.
    Box(
        modifier = sizeModifier
            .onGloballyPositioned { coords ->
                val parentHeight = coords.parentLayoutCoordinates?.size?.height ?: 0
                if (parentHeight > 0) {
                    if (parentHeight != rowHeightPx) rowHeightPx = parentHeight
                    attachment.attach(parentHeight)
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        TrackHoverQueueOverlay(
            visible = rowHovered,
            onAddAfterCurrent = onAddAfterCurrent,
            onAddToEnd = onAddToEnd,
            modifier = Modifier
                // Sit cleanly to the left of the duration column (48.dp) and right-side controls.
                .padding(end = SaltTheme.dimens.padding * 3 + 72.dp),
        )
    }
}

private object TrackRowNodes : LayoutNodes() {
    fun available(item: Any): Boolean =
        node.isInstance(item) && attached.invoke(item) == true && deactivated.invoke(item) == false

    fun modifier(item: Any): Modifier = read.invoke(item) as Modifier

    fun set(item: Any, modifier: Modifier) {
        write.invoke(item, modifier)
    }
}

private class RowHoverAttachment {
    private class Applied(val target: Any, val original: Modifier, val decorated: Modifier)

    var innerBox: LayoutInfo? = null
    var onHoverChanged: (Boolean) -> Unit = {}
    private val hoverModifier = PassiveRowHoverElement(this)
    private var applied: Applied? = null

    fun attach(rowHeightPx: Int) {
        val target = resolveRowRoot(rowHeightPx) ?: return
        val current = applied
        if (current != null && current.target === target &&
            TrackRowNodes.available(target) && TrackRowNodes.modifier(target) === current.decorated
        ) return
        restore()
        if (!TrackRowNodes.available(target)) return
        val original = TrackRowNodes.modifier(target)
        val decorated = original.then(hoverModifier)
        TrackRowNodes.set(target, decorated)
        applied = Applied(target, original, decorated)
    }

    fun restore() {
        val previous = applied ?: return
        applied = null
        if (TrackRowNodes.available(previous.target) &&
            TrackRowNodes.modifier(previous.target) === previous.decorated
        ) {
            TrackRowNodes.set(previous.target, previous.original)
        }
    }

    // Climb from Inner Box to the outermost ancestor sharing the exact row height (SelectableLazyItem root).
    // Attaching a passive Initial-pass hover listener there observes hover across the entire row without
    // interfering with SPW's right-click / combinedClickable layer or LazyColumn scrolling.
    private fun resolveRowRoot(rowHeightPx: Int): Any? {
        var current = innerBox ?: return null
        while (true) {
            val parent = current.parentInfo ?: break
            if (!parent.isAttached) break
            val parentHeight = runCatching { parent.coordinates.size.height }.getOrDefault(-1)
            if (parentHeight != rowHeightPx) break
            current = parent
        }
        return current
    }
}

private class PassiveRowHoverElement(
    private val attachment: RowHoverAttachment,
) : ModifierNodeElement<PassiveRowHoverNode>() {
    override fun create() = PassiveRowHoverNode(attachment)
    override fun update(node: PassiveRowHoverNode) {
        node.attachment = attachment
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "passiveRowHover"
    }
    override fun equals(other: Any?): Boolean =
        other is PassiveRowHoverElement && attachment === other.attachment
    override fun hashCode(): Int = System.identityHashCode(attachment)
}

private class PassiveRowHoverNode(
    var attachment: RowHoverAttachment,
) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass != PointerEventPass.Initial) return
        when (pointerEvent.type) {
            PointerEventType.Enter, PointerEventType.Move -> attachment.onHoverChanged(true)
            PointerEventType.Exit -> attachment.onHoverChanged(false)
        }
    }

    override fun onCancelPointerInput() {
        attachment.onHoverChanged(false)
    }

    override fun onDetach() {
        attachment.onHoverChanged(false)
    }
}

@Composable
internal fun TrackHoverQueueOverlay(
    visible: Boolean,
    onAddAfterCurrent: () -> Unit,
    onAddToEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = if (visible) 120 else 90),
    )
    val scale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.94f,
        animationSpec = tween(durationMillis = if (visible) 120 else 90),
    )
    if (!visible && alpha <= 0.01f) return

    val pillShape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            }
            .clip(pillShape)
            .background(SaltTheme.colors.subBackground)
            .border(0.5.dp, SaltTheme.colors.stroke, pillShape)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QueueAddIconButton(
            variant = QueueAddVariant.AfterCurrent,
            enabled = visible,
            onClick = onAddAfterCurrent,
        )
        QueueAddIconButton(
            variant = QueueAddVariant.AtQueueEnd,
            enabled = visible,
            onClick = onAddToEnd,
        )
    }
}

@Composable
private fun QueueAddIconButton(
    variant: QueueAddVariant,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember(variant) { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()

    val iconColor = when {
        hovered || pressed -> SaltTheme.colors.highlight
        else -> SaltTheme.colors.subText
    }
    val backgroundColor = when {
        pressed -> SaltTheme.colors.highlight.copy(alpha = 0.22f)
        hovered -> SaltTheme.colors.highlight.copy(alpha = 0.14f)
        else -> Color.Transparent
    }
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = tween(durationMillis = 80),
    )

    TooltipArea(
        tooltip = {
            QueueActionTooltip(text = variant.label)
        },
        delayMillis = 350,
        tooltipPlacement = TooltipPlacement.CursorPoint(
            alignment = Alignment.TopCenter,
            offset = DpOffset(0.dp, (-8).dp),
        ),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(backgroundColor)
                .hoverable(interaction)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = variant.label,
                    onClick = onClick,
                )
                .semantics { contentDescription = variant.label },
            contentAlignment = Alignment.Center,
        ) {
            VariantPlusIcon(
                variant = variant,
                color = iconColor,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer {
                        scaleX = pressScale
                        scaleY = pressScale
                    },
            )
        }
    }
}

@Composable
private fun QueueActionTooltip(text: String) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(SaltTheme.colors.popup)
            .border(0.5.dp, SaltTheme.colors.stroke, shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = SaltTheme.colors.text,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Paired queue-position variant plus icons on a 24x24 grid:
 * - [QueueAddVariant.AfterCurrent]: prominent '+' at the top of the queue lines (insert next).
 * - [QueueAddVariant.AtQueueEnd]: prominent '+' at the bottom of the queue lines (append to end).
 * All strokes are strictly horizontal/vertical for crisp rendering at every DPI scale.
 */
@Composable
internal fun VariantPlusIcon(
    variant: QueueAddVariant,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val unit = size.minDimension / 24f
        val lineStroke = 1.65f * unit
        val plusStroke = 1.85f * unit
        val lineColor = color.copy(alpha = color.alpha * 0.68f)

        fun line(x1: Float, y1: Float, x2: Float, y2: Float, c: Color, stroke: Float) {
            drawLine(
                color = c,
                start = Offset(x1 * unit, y1 * unit),
                end = Offset(x2 * unit, y2 * unit),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }

        fun plus(cx: Float, cy: Float, arm: Float) {
            line(cx - arm, cy, cx + arm, cy, color, plusStroke)
            line(cx, cy - arm, cx, cy + arm, color, plusStroke)
        }

        when (variant) {
            QueueAddVariant.AfterCurrent -> {
                // Top row: short lead-in bar + prominent '+' (insert right after current).
                line(3.5f, 7.5f, 9.5f, 7.5f, lineColor, lineStroke)
                plus(cx = 16.5f, cy = 7.5f, arm = 3.8f)
                // Remaining queue lines underneath.
                line(3.5f, 14.5f, 19.5f, 14.5f, lineColor, lineStroke)
                line(3.5f, 19.5f, 19.5f, 19.5f, lineColor, lineStroke)
            }

            QueueAddVariant.AtQueueEnd -> {
                // Existing queue lines on top.
                line(3.5f, 4.5f, 19.5f, 4.5f, lineColor, lineStroke)
                line(3.5f, 9.5f, 19.5f, 9.5f, lineColor, lineStroke)
                // Bottom row: short lead-in bar + prominent '+' (append to tail).
                line(3.5f, 16.5f, 9.5f, 16.5f, lineColor, lineStroke)
                plus(cx = 16.5f, cy = 16.5f, arm = 3.8f)
            }
        }
    }
}
