package app.anora2d

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Drag vertically to reorder: calls onStep(-1 up / +1 down) every time the finger travels one row. */
@Composable
fun Modifier.dragReorder(key: Any, rowDp: Float, longPress: Boolean, onStep: (Int) -> Unit, onDone: () -> Unit): Modifier {
    val step = rememberUpdatedState(onStep); val done = rememberUpdatedState(onDone)
    return this.pointerInput(key, longPress) {
        var acc = 0f
        val row = rowDp.dp.toPx()
        fun move(dy: Float) {
            acc += dy
            while (acc > row) { acc -= row; step.value(1) }
            while (acc < -row) { acc += row; step.value(-1) }
        }
        if (longPress) detectDragGesturesAfterLongPress(onDragStart = { _: Offset -> acc = 0f }, onDragEnd = { done.value() }, onDragCancel = { done.value() }) { c, d -> c.consume(); move(d.y) }
        else detectDragGestures(onDragStart = { _: Offset -> acc = 0f }, onDragEnd = { done.value() }, onDragCancel = { done.value() }) { c, d -> c.consume(); move(d.y) }
    }
}
