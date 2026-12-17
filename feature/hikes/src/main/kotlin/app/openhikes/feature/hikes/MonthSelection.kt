package app.openhikes.feature.hikes

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.floor

/**
 * The chosen month, kept by month number so a change of units or of the hikes summed keeps the
 * same month chosen. Only leaves read [index].
 */
@Stable
internal class MonthSelection(private val selectedMonth: MutableState<Int?>, private val monthNumbers: List<Int>) {
    val count: Int get() = monthNumbers.size

    /** The chosen month's place in the chart, or `null` for the whole year. */
    val index: Int?
        get() = selectedMonth.value?.let { month -> monthNumbers.indexOf(month).takeIf { it >= 0 } }

    fun select(index: Int) {
        selectedMonth.value = monthNumbers.getOrNull(index)
    }

    /** Chooses the month at [index], or goes back to the year when it is already chosen. */
    fun toggle(index: Int) {
        if (this.index == index) clear() else select(index)
    }

    /** Moves by [delta] months, starting from the first or last month when none is chosen. */
    fun step(delta: Int) {
        if (count == 0) return
        val current = index
        val next = when {
            current != null -> (current + delta).coerceIn(0, count - 1)
            delta > 0 -> 0
            else -> count - 1
        }
        select(next)
    }

    fun clear() {
        selectedMonth.value = null
    }
}

/**
 * A tap chooses the month under it, or goes back to the year on the month already chosen; a
 * horizontal drag scrubs. The drag claims a pointer only past the horizontal touch slop, so a
 * vertical drag still scrolls the sheet.
 */
internal fun Modifier.monthPointerInput(selection: MonthSelection, count: Int, isRtl: Boolean): Modifier = this
    .pointerInput(selection, count, isRtl) {
        detectTapGestures { offset ->
            monthIndexAt(offset.x, size.width.toFloat(), count, isRtl)?.let(selection::toggle)
        }
    }
    .pointerInput(selection, count, isRtl) {
        detectHorizontalDragGestures(
            onDragStart = { offset ->
                monthIndexAt(offset.x, size.width.toFloat(), count, isRtl)?.let(selection::select)
            }
        ) { change, _ ->
            change.consume()
            monthIndexAt(change.position.x, size.width.toFloat(), count, isRtl)?.let(selection::select)
        }
    }

/** The arrow keys step through the months in the reading direction, and Escape shows the year. */
internal fun Modifier.monthKeys(selection: MonthSelection, isRtl: Boolean): Modifier = onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
    val forward = if (isRtl) Key.DirectionLeft else Key.DirectionRight
    val backward = if (isRtl) Key.DirectionRight else Key.DirectionLeft
    val delta = when (event.key) {
        forward -> 1
        backward -> -1
        else -> 0
    }
    when {
        delta != 0 -> {
            selection.step(delta)
            true
        }
        event.key == Key.Escape && selection.index != null -> {
            selection.clear()
            true
        }
        else -> false
    }
}

/** The month under [x] in a plot [width] wide of [count] equal columns, mirrored right to left. */
internal fun monthIndexAt(x: Float, width: Float, count: Int, isRtl: Boolean): Int? {
    if (count <= 0 || width <= 0f) return null
    val column = floor(x / (width / count)).toInt().coerceIn(0, count - 1)
    return if (isRtl) count - 1 - column else column
}
