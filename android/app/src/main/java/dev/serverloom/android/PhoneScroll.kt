package dev.serverloom.android

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

// Draw on the viewport only. Keep touch, accessibility and fling handling native.
@Composable
private fun Modifier.scrollHint(
    moving: Boolean,
    horizontal: Boolean,
    position: () -> Pair<Float, Float>?,
): Modifier {
    val visibility by animateFloatAsState(
        if (moving) 1f else 0f,
        animationSpec = if (moving) tween(75) else tween(280, delayMillis = 380),
        label = "Scroll hint",
    )
    val tint = Accent
    return drawWithContent {
        drawContent()
        if (visibility <= 0f) return@drawWithContent
        val (progress, visible) = position() ?: return@drawWithContent
        val inset = 4.dp.toPx()
        val width = if (horizontal) 2.dp.toPx() else 3.dp.toPx()
        val length = (if (horizontal) size.width else size.height) - inset * 2
        if (length <= 0f) return@drawWithContent
        val thumb = (length * visible).coerceIn(minOf(26.dp.toPx(), length), length)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val fraction = if (rtl && horizontal) 1f - progress else progress
        val start = inset + (length - thumb) * fraction.coerceIn(0f, 1f)
        val offset = if (horizontal) Offset(start, size.height - width)
            else Offset(if (rtl) 1.dp.toPx() else size.width - width - 1.dp.toPx(), start)
        drawRoundRect(
            tint.copy(alpha = .64f * visibility), offset,
            if (horizontal) Size(thumb, width) else Size(width, thumb),
            CornerRadius(width / 2),
        )
    }
}

private fun ScrollState.thumb(): Pair<Float, Float>? {
    if (maxValue <= 0 || maxValue == Int.MAX_VALUE || viewportSize <= 0) return null
    return value.toFloat() / maxValue to viewportSize.toFloat() / (viewportSize + maxValue)
}

@Composable
internal fun Modifier.phoneVertical(state: ScrollState): Modifier =
    scrollHint(state.isScrollInProgress, false, state::thumb).verticalScroll(state)

@Composable
internal fun Modifier.phoneHorizontal(state: ScrollState): Modifier =
    scrollHint(state.isScrollInProgress, true, state::thumb).horizontalScroll(state)

// Variable-height cards: include fractions of both edge items without
// measuring or composing any off-screen rows.
private fun LazyListState.thumb(): Pair<Float, Float>? {
    if (!canScrollBackward && !canScrollForward) return null
    val layout = layoutInfo
    val first = layout.visibleItemsInfo.firstOrNull() ?: return null
    val last = layout.visibleItemsInfo.last()
    val from = first.index + ((layout.viewportStartOffset - first.offset).toFloat() / first.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    val to = last.index + ((layout.viewportEndOffset - last.offset).toFloat() / last.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    val span = to - from
    val total = layout.totalItemsCount.coerceAtLeast(1).toFloat()
    val progress = when {
        !canScrollBackward -> 0f
        !canScrollForward -> 1f
        else -> from / (total - span).coerceAtLeast(.001f)
    }
    return progress to span / total
}

@Composable
internal fun PhoneList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier.scrollHint(state.isScrollInProgress, false, state::thumb),
        state = state, contentPadding = contentPadding,
        verticalArrangement = verticalArrangement, content = content,
    )
}
