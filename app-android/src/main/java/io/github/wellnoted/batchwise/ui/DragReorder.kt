package io.github.wellnoted.batchwise.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

/** Where a row dragged by [dragY] pixels from [from] lands among [count] rows of [rowPx] each. */
internal fun dropIndex(from: Int, dragY: Float, rowPx: Float, count: Int): Int = (from + (dragY / rowPx).roundToInt()).coerceIn(0, (count - 1).coerceAtLeast(0))

/**
 * A list whose rows are picked up with a long press and dragged to a new place; [onMove] gets the row's old and new
 * index when it's dropped. Rows have one fixed height ([rowHeight]) so the others can slide out of the way as it passes.
 * [row] is given the item and whether it's the one being dragged.
 */
@Composable
internal fun <T> DragReorderList(items: List<T>, rowHeight: Dp, onMove: (from: Int, to: Int) -> Unit, modifier: Modifier = Modifier, row: @Composable (item: T, dragging: Boolean) -> Unit) {
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    val haptic = LocalHapticFeedback.current
    var dragging by remember { mutableStateOf<Int?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    Column(modifier.fillMaxWidth()) {
        items.forEachIndexed { i, item ->
            val from = dragging
            val to = from?.let { dropIndex(it, dragY, rowPx, items.size) }
            val shift = when {
                from == null || to == null || i == from -> 0f
                from < i && i <= to -> -rowPx
                to <= i && i < from -> rowPx
                else -> 0f
            }
            Box(
                Modifier.fillMaxWidth().height(rowHeight).zIndex(if (from == i) 1f else 0f)
                    .graphicsLayer { translationY = if (from == i) dragY else shift; if (from == i) { scaleX = 1.02f; scaleY = 1.02f } }
                    .pointerInput(i, items.size) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragging = i; dragY = 0f; haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onDrag = { change, amount -> change.consume(); dragY += amount.y },
                            onDragEnd = {
                                val target = dropIndex(i, dragY, rowPx, items.size)
                                dragging = null; dragY = 0f
                                if (target != i) onMove(i, target)
                            },
                            onDragCancel = { dragging = null; dragY = 0f },
                        )
                    },
            ) { row(item, from == i) }
        }
    }
}
