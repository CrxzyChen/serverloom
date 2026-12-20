package dev.serverloom.android

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val cardShape = RoundedCornerShape(12.dp)
private val actionWidth = 68.dp
private val gutter = 6.dp
private val revealWidth = (actionWidth + gutter) * 2

@Composable
internal fun SwipeHostCard(
    host: Host,
    expanded: Boolean,
    enabled: Boolean,
    onExpand: (Boolean) -> Unit,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val distance = with(density) { revealWidth.toPx() }
    val fling = with(density) { 500.dp.toPx() }
    var drag by remember(host.revision) { mutableStateOf<Float?>(null) }
    val settled by
        animateFloatAsState(
            targetValue = drag ?: if (expanded) 1f else 0f,
            animationSpec = if (drag == null) tween(170) else snap(),
            label = "Host actions",
        )
    val progress = drag ?: settled
    // The only two resting positions are closed and revealed. Even a full
    // width fling never triggers an action or removes the host.
    val swipe = rememberDraggableState { delta ->
        drag = ((drag ?: settled) - delta / distance).coerceIn(0f, 1f)
    }
    Box(
        Modifier.fillMaxWidth()
            .clip(cardShape)
            .draggable(
                state = swipe,
                orientation = Orientation.Horizontal,
                enabled = enabled,
                onDragStarted = { if (!expanded) onExpand(false) },
                onDragStopped = { velocity ->
                    val at = drag ?: settled
                    drag = null
                    onExpand(
                        when {
                            velocity <= -fling -> true
                            velocity >= fling -> false
                            else -> at >= .5f
                        }
                    )
                },
            )
    ) {
        if (progress > 0f) {
            val active = expanded && enabled && drag == null
            Row(
                Modifier.matchParentSize().wrapContentWidth(AbsoluteAlignment.Right),
                horizontalArrangement = Arrangement.spacedBy(gutter),
            ) {
                HostAction(host.name, "编辑", Icons.Outlined.Edit, Accent, active, onEdit)
                HostAction(host.name, "删除", Icons.Outlined.DeleteOutline, Bad, active, onDelete)
            }
        }
        // Keep the normal content measured so even a tall alert card keeps
        // its place in the list. Show the identity in the exposed space.
        Column(
            Modifier.fillMaxWidth()
                .absoluteOffset { IntOffset(-(progress * distance).roundToInt(), 0) }
                .clip(cardShape)
                .background(Panel)
                .then(if (progress > 0f) Modifier.clearAndSetSemantics {} else Modifier)
                .combinedClickable(
                    onClickLabel = "查看主机",
                    onLongClickLabel = "显示主机操作",
                    onLongClick = if (enabled) ({ onExpand(!expanded) }) else null,
                    onClick = onOpen,
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
        if (progress > 0f) {
            Column(
                Modifier.matchParentSize()
                    .absolutePadding(right = revealWidth * progress)
                    .alpha((progress * 3f).coerceAtMost(1f))
                    .clip(cardShape)
                    .background(Panel)
                    .clickable(onClickLabel = "收起操作") { onExpand(false) }
                    .padding(horizontal = 14.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
            ) {
                Text(
                    host.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    host.address,
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HostAction(
    name: String,
    label: String,
    icon: ImageVector,
    tint: Color,
    enabled: Boolean,
    action: () -> Unit,
) {
    Column(
        Modifier.width(actionWidth)
            .fillMaxHeight()
            .clip(cardShape)
            .background(tint.copy(alpha = .16f).compositeOver(Panel))
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = "$label $name",
                onClick = action,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = tint)
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = tint)
    }
}
