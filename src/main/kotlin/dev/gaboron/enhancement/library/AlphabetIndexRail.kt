package dev.gaboron.enhancement.library

import androidx.compose.animation.core.Spring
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
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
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
import kotlin.math.abs
import kotlin.math.exp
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

// Match SPW's actual PinyinConverter + natural comparator order: digits ('0'), letters ('A'..'Z'), symbols ('#').
private val ASCENDING_ALPHABET = listOf('0') + ('A'..'Z') + '#'
private val DESCENDING_ALPHABET = ASCENDING_ALPHABET.asReversed()
// Angular frequency omega = sqrt(stiffness) for SPW's critically damped Spring.StiffnessLow.
// Clamping carried velocity to |v| <= omega * |remaining| guarantees zero overshoot.
private val SPRING_OMEGA = sqrt(Spring.StiffnessLow)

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

// When a stickyHeader is pinned at offset 0, Compose keeps it at visible[0] even if
// the user is scrolled deep inside that section (visible[1].index > visible[0].index + 1).
internal fun firstContentItem(
    visible: List<LazyListItemInfo>,
    accepts: (LazyListItemInfo) -> Boolean = { true },
): LazyListItemInfo? {
    val start = if (hasPinnedHeader(visible)) 1 else 0
    for (i in start until visible.size) {
        val item = visible[i]
        if (accepts(item)) return item
    }
    return null
}

private fun hasPinnedHeader(visible: List<LazyListItemInfo>): Boolean =
    visible.size >= 2 && visible[1].index > visible[0].index + 1

/**
 * Scroll continuously from the current position to [targetIndex] in a single unbroken
 * critically damped spring pass (matching SPW's Spring.StiffnessLow) without snapping
 * or restarting animations when the target enters view.
 */
internal suspend fun smoothScrollToIndex(
    state: LazyListState,
    targetIndex: Int,
    hasStickyHeaders: Boolean = false,
    sectionIndices: Set<Int> = emptySet(),
) {
    val total = state.layoutInfo.totalItemsCount
    if (total <= 0) return
    val target = targetIndex.coerceIn(0, total - 1)
    var lastHeaderSize = 0
    fun visibleOffset(): Float? {
        val visible = state.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) return null
        val pinned = hasPinnedHeader(visible)
        var header: LazyListItemInfo? = null
        var firstTrack: LazyListItemInfo? = null
        for (i in visible.indices) {
            val item = visible[i]
            if (item.index == target && header == null) {
                if (!hasStickyHeaders) return item.offset.toFloat()
                header = item
                lastHeaderSize = item.size
            } else if (hasStickyHeaders && item.index == target + 1 && firstTrack == null) {
                firstTrack = item
            }
            if (header != null && firstTrack != null) break
        }
        if (!hasStickyHeaders) return null
        if (header == null && lastHeaderSize == 0) {
            val sample = visible.firstOrNull { it.index in sectionIndices }
                ?: if (pinned) visible[0] else null
            if (sample != null) lastHeaderSize = sample.size
        }
        // A pinned header's offset no longer tracks its section. Measure from the first song.
        if (firstTrack != null) return (firstTrack.offset - lastHeaderSize).toFloat()
        if (pinned && header === visible[0]) return null
        return header?.offset?.toFloat()
    }
    state.smoothScrollToTarget(
        visibleOffset = ::visibleOffset,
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
    val visible = state.layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) return null
    val first = firstContentItem(visible) ?: return null
    val last = visible.last()
    val spanItems = (last.index - first.index + 1).coerceAtLeast(1)
    val spanPx = (last.offset + last.size - first.offset).coerceAtLeast(1)
    val avgStep = spanPx.toFloat() / spanItems
    return (target - first.index) * avgStep + first.offset
}

// Layout normally reports each row contiguously. Unknown rows do not contribute,
// and reordered items during placement animations still count toward their own row.
internal fun widestVisibleRow(visible: List<LazyGridItemInfo>): Int {
    var previous = -1
    var count = 0
    var widest = 1
    for (i in visible.indices) {
        val row = visible[i].row
        if (row < 0) continue
        if (row < previous) {
            val counts = HashMap<Int, Int>()
            for (item in visible) {
                val key = item.row
                if (key < 0) continue
                val total = (counts[key] ?: 0) + 1
                counts[key] = total
                widest = maxOf(widest, total)
            }
            return widest
        }
        count = if (row == previous) count + 1 else 1
        widest = maxOf(widest, count)
        previous = row
    }
    return widest
}

private fun estimateGridDelta(state: LazyGridState, target: Int): Float? {
    val visible = state.layoutInfo.visibleItemsInfo
    if (visible.isEmpty()) return null
    val itemsPerRow = widestVisibleRow(visible)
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

private suspend fun ScrollableState.smoothScrollToTarget(
    visibleOffset: () -> Float?,
    estimateDelta: () -> Float?,
) {
    val initialRemaining = visibleOffset() ?: estimateDelta() ?: return
    if (abs(initialRemaining) < 0.5f) return
    if (initialRemaining > 0f && !canScrollForward) return
    if (initialRemaining < 0f && !canScrollBackward) return

    scroll {
        var lastNanos = -1L
        var velocity = 0f
        var stallFrames = 0
        while (true) {
            val frameNanos = withFrameNanos { it }
            if (lastNanos < 0L) {
                lastNanos = frameNanos
                continue
            }
            val dt = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            lastNanos = frameNanos

            val exact = visibleOffset()
            val remaining = exact ?: estimateDelta() ?: return@scroll
            if (abs(remaining) <= 0.5f) {
                if (exact != null && exact != 0f) scrollBy(exact)
                return@scroll
            }

            // Analytical critically damped spring step toward dynamic remaining distance:
            // absorbs estimate drift smoothly with zero restart and zero overshoot.
            velocity = clampSpringVelocity(velocity, remaining)
            val decay = exp(-SPRING_OMEGA * dt)
            val c1 = -remaining
            val c2 = velocity + SPRING_OMEGA * c1
            val nextError = (c1 + c2 * dt) * decay
            velocity = (c2 - SPRING_OMEGA * (c1 + c2 * dt)) * decay
            val step = nextError - c1

            if (abs(step) < 0.01f && exact != null && abs(exact) <= 1f) {
                scrollBy(exact)
                return@scroll
            }
            val consumed = scrollBy(step)
            if (abs(step) > 0.5f && abs(consumed) < 0.01f) {
                stallFrames += 1
                if (stallFrames >= 2) return@scroll
            } else {
                stallFrames = 0
            }
            val afterExact = visibleOffset()
            if (afterExact != null && abs(afterExact) <= 0.5f) {
                if (afterExact != 0f) scrollBy(afterExact)
                return@scroll
            }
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
