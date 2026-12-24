package dev.gaboron.enhancement.library

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.sqrt

internal data class AlphabetSection(
    val key: Char,
    val targetIndex: Int,
)

internal data class AlphabetEntry(
    val label: String,
    val key: Char,
    val targetIndex: Int?,
)

internal data class AlphabetIndexData(
    val entries: List<AlphabetEntry>,
    val sections: List<AlphabetSection>,
    val topPadding: Dp,
    val bottomPadding: Dp,
)

private val ASCENDING_ALPHABET = listOf('#') + ('A'..'Z')
private val DESCENDING_ALPHABET = ASCENDING_ALPHABET.asReversed()
private val SCROLL_SPRING = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessLow,
)
// Angular frequency omega = sqrt(stiffness) for a critically damped spring.
// Clamping carried velocity to |v| <= omega * |remaining| guarantees zero overshoot.
private val SPRING_OMEGA = sqrt(Spring.StiffnessLow)
private const val MAX_SCROLL_PASSES = 6

internal fun buildAlphabetIndex(
    groups: List<Pair<Char, Int>>,
    hasHeader: Boolean,
    descending: Boolean,
    topPadding: Dp,
    bottomPadding: Dp,
): AlphabetIndexData? {
    if (groups.isEmpty()) return null
    val sections = ArrayList<AlphabetSection>(groups.size)
    val targets = LinkedHashMap<Char, Int>(groups.size)
    var index = if (hasHeader) 1 else 0
    for ((rawKey, count) in groups) {
        val key = rawKey.uppercaseChar()
        if (key !in targets) {
            targets[key] = index
            sections += AlphabetSection(key, index)
        }
        index += if (hasHeader) count + 1 else count
    }
    if (sections.isEmpty()) return null
    val ordered = if (descending) DESCENDING_ALPHABET else ASCENDING_ALPHABET
    val known = ordered.toHashSet()
    val entries = ArrayList<AlphabetEntry>(ordered.size + targets.size)
    for (key in ordered) {
        entries += AlphabetEntry(label = key.toString(), key = key, targetIndex = targets[key])
    }
    for (section in sections) {
        if (section.key !in known) {
            entries += AlphabetEntry(label = section.key.toString(), key = section.key, targetIndex = section.targetIndex)
        }
    }
    return AlphabetIndexData(
        entries = entries,
        sections = sections,
        topPadding = topPadding,
        bottomPadding = bottomPadding,
    )
}

internal fun activeLetterForIndex(sections: List<AlphabetSection>, firstVisibleIndex: Int): Char? {
    if (sections.isEmpty()) return null
    var active = sections.first().key
    for (section in sections) {
        if (section.targetIndex <= firstVisibleIndex) {
            active = section.key
        } else {
            break
        }
    }
    return active
}

// Keep a clear gap between the index rail and SPW's VerticalScrollbar:
// 10.dp thickness + 0.5.dp * 2 padding on Windows/Linux; 14.dp + 2.dp * 2 on macOS.
internal fun scrollbarClearance(): Dp =
    if (System.getProperty("os.name").orEmpty().startsWith("Mac", ignoreCase = true)) 23.dp else 16.dp

/**
 * Smoothly scroll from the current position to [targetIndex] using SPW's non-linear spring curve
 * (Spring.StiffnessLow, critically damped) without snapping straight to the target first.
 */
internal suspend fun smoothScrollToIndex(state: LazyListState, targetIndex: Int) {
    val total = state.layoutInfo.totalItemsCount
    if (total <= 0) return
    val target = targetIndex.coerceIn(0, total - 1)
    state.smoothScrollToTarget(
        visibleOffset = { state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.offset?.toFloat() },
        estimateDelta = { estimateListDelta(state, target) },
    )
}

internal suspend fun smoothScrollToIndex(state: LazyGridState, targetIndex: Int) {
    val total = state.layoutInfo.totalItemsCount
    if (total <= 0) return
    val target = targetIndex.coerceIn(0, total - 1)
    state.smoothScrollToTarget(
        visibleOffset = { state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }?.offset?.y?.toFloat() },
        estimateDelta = { estimateGridDelta(state, target) },
    )
}

private fun estimateListDelta(state: LazyListState, target: Int): Float? {
    val info = state.layoutInfo
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return null
    val first = visible.first()
    val last = visible.last()
    val spanItems = (last.index - first.index + 1).coerceAtLeast(1)
    val spanPx = (last.offset + last.size - first.offset).coerceAtLeast(1)
    val avgStep = spanPx.toFloat() / spanItems
    return (target - first.index) * avgStep + first.offset
}

private fun estimateGridDelta(state: LazyGridState, target: Int): Float? {
    val info = state.layoutInfo
    val visible = info.visibleItemsInfo
    if (visible.isEmpty()) return null
    val itemsPerRow = visible
        .mapNotNull { item -> item.row.takeIf { it >= 0 }?.let { it to item.index } }
        .groupBy({ it.first }, { it.second })
        .values
        .maxOfOrNull { it.size }
        ?.coerceAtLeast(1)
        ?: 1
    val first = visible.first()
    val last = visible.last()
    val firstRow = if (first.row >= 0) first.row else first.index / itemsPerRow
    val lastRow = if (last.row >= 0) last.row else last.index / itemsPerRow
    val rowSpan = (lastRow - firstRow + 1).coerceAtLeast(1)
    val rowSpanPx = (last.offset.y + last.size.height - first.offset.y).coerceAtLeast(1)
    val avgRowStep = rowSpanPx.toFloat() / rowSpan
    val targetRow = target / itemsPerRow
    return (targetRow - firstRow) * avgRowStep + first.offset.y
}

private data class ApproachHandoff(
    val remaining: Float,
    val velocity: Float,
)

private class HandoffSignal(val handoff: ApproachHandoff) : CancellationException()

private suspend fun ScrollableState.smoothScrollToTarget(
    visibleOffset: () -> Float?,
    estimateDelta: () -> Float?,
) {
    var carriedVelocity = 0f
    repeat(MAX_SCROLL_PASSES) {
        val exact = visibleOffset()
        if (exact != null) {
            if (abs(exact) < 0.5f) return
            val clampedVelocity = clampSpringVelocity(carriedVelocity, exact)
            scroll {
                var previous = 0f
                AnimationState(initialValue = 0f, initialVelocity = clampedVelocity).animateTo(
                    targetValue = exact,
                    animationSpec = SCROLL_SPRING,
                ) {
                    val delta = value - previous
                    previous = value
                    val consumed = scrollBy(delta)
                    if (abs(delta) > 0.5f && abs(consumed) < 0.01f) {
                        cancelAnimation()
                    }
                }
            }
            return
        }

        val estimate = estimateDelta() ?: return
        if (abs(estimate) < 0.5f) return
        if (estimate > 0f && !canScrollForward) return
        if (estimate < 0f && !canScrollBackward) return

        val handoff = try {
            var previous = 0f
            val clampedVelocity = clampSpringVelocity(carriedVelocity, estimate)
            scroll {
                AnimationState(initialValue = 0f, initialVelocity = clampedVelocity).animateTo(
                    targetValue = estimate,
                    animationSpec = SCROLL_SPRING,
                ) {
                    val delta = value - previous
                    previous = value
                    val consumed = scrollBy(delta)
                    if (abs(delta) > 0.5f && abs(consumed) < 0.01f) {
                        cancelAnimation()
                        return@animateTo
                    }
                    val nowVisible = visibleOffset()
                    if (nowVisible != null) {
                        throw HandoffSignal(ApproachHandoff(remaining = nowVisible, velocity = velocity))
                    }
                }
            }
            null
        } catch (signal: HandoffSignal) {
            signal.handoff
        }

        if (handoff != null) {
            carriedVelocity = handoff.velocity
            if (abs(handoff.remaining) < 0.5f) return
        } else {
            carriedVelocity = 0f
            if (visibleOffset() == null && !canScrollForward && !canScrollBackward) return
            val nextEstimate = estimateDelta() ?: return
            if (nextEstimate > 0f && !canScrollForward) return
            if (nextEstimate < 0f && !canScrollBackward) return
        }
    }
}

private fun clampSpringVelocity(velocity: Float, remaining: Float): Float {
    if (remaining == 0f) return 0f
    val sameDirection = (velocity > 0f && remaining > 0f) || (velocity < 0f && remaining < 0f)
    if (!sameDirection) return 0f
    val maxSpeed = SPRING_OMEGA * abs(remaining)
    return velocity.coerceIn(-maxSpeed, maxSpeed)
}

@Composable
internal fun AlphabetIndexRail(
    data: AlphabetIndexData,
    activeKey: Char?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier.fillMaxHeight().width(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        val count = data.entries.size.coerceAtLeast(1)
        val slotHeight = (maxHeight / count).coerceIn(11.dp, 18.dp)
        val fontSize = when {
            slotHeight >= 15.dp -> 11.sp
            slotHeight >= 13.dp -> 10.sp
            else -> 9.sp
        }
        val needsScroll = slotHeight * count > maxHeight
        val columnModifier = if (needsScroll) {
            Modifier.verticalScroll(rememberScrollState())
        } else {
            Modifier
        }
        Column(
            modifier = columnModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            for (entry in data.entries) {
                val targetIndex = entry.targetIndex
                val enabled = targetIndex != null
                val selected = enabled && entry.key == activeKey
                val interaction = remember(entry.key) { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val textColor = when {
                    selected -> SaltTheme.colors.highlight
                    hovered && enabled -> SaltTheme.colors.text
                    enabled -> SaltTheme.colors.subText
                    else -> SaltTheme.colors.subText.copy(alpha = 0.25f)
                }
                val backgroundColor = if (enabled && (hovered || selected)) {
                    SaltTheme.colors.highlight.copy(alpha = if (hovered) 0.16f else 0.10f)
                } else {
                    SaltTheme.colors.highlight.copy(alpha = 0f)
                }
                val cellModifier = Modifier
                    .width(18.dp)
                    .height(slotHeight)
                    .clip(RoundedCornerShape(4.dp))
                    .background(backgroundColor)
                    .let { base ->
                        if (enabled) {
                            base
                                .hoverable(interaction)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                    role = Role.Button,
                                    onClickLabel = entry.label,
                                ) { onSelect(targetIndex) }
                        } else {
                            base
                        }
                    }
                    .semantics { contentDescription = entry.label }
                Box(modifier = cellModifier, contentAlignment = Alignment.Center) {
                    Text(
                        text = entry.label,
                        color = textColor,
                        fontSize = fontSize,
                        lineHeight = fontSize,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
