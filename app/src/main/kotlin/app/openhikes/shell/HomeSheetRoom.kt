package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.roundToInt

/** No shortfall: where the home screen has the same room as the screens opened over it. */
internal val NoHomeShortfall: () -> Int = { 0 }

/**
 * Lays the home screen out in no more room than its own sheet gives it: [shortfall] is how many
 * pixels taller than the home screen's own sheet ever is the sheet holding the back stack is right
 * now, read while measuring only, so the sheet moving never recomposes anything.
 *
 * On a phone the expanded home sheet stops below the floating search and chips, which leave as
 * soon as a route opens, so the sheet rises by their height in the same frame. The home screen is
 * still composed then, leaving in the transition, and again while a predictive Back shows it under
 * the route being closed; measured in the taller sheet, a list scrolled to its end would scroll
 * back to fill it and keep that pulled-back place, so Back would bring the list home short of
 * where the hiker left it. Kept to its own sheet's height, at whatever detent and in whatever
 * window the sheet is in now, nothing in it is measured into a height it never has on screen. The
 * room it leaves at the bottom of the expanded sheet meanwhile is covered by the route over it.
 */
@Composable
internal fun FitHomeToItsSheet(shortfall: () -> Int, content: @Composable () -> Unit) {
    Layout(content = content) { measurables, constraints ->
        val maxHeight = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - shortfall()).coerceAtLeast(0)
        } else {
            constraints.maxHeight
        }
        val childConstraints = constraints.copy(
            minHeight = constraints.minHeight.coerceAtMost(maxHeight),
            maxHeight = maxHeight
        )
        val placeables = measurables.map { it.measure(childConstraints) }
        val width = constraints.constrainWidth(placeables.maxOfOrNull { it.width } ?: 0)
        val height = constraints.constrainHeight(placeables.maxOfOrNull { it.height } ?: 0)
        layout(width, height) {
            placeables.forEach { it.place(0, 0) }
        }
    }
}

/**
 * The [FitHomeToItsSheet] shortfall of the compact sheet: how far its top is above where the
 * expanded sheet stops on the home screen, [homeExpandedTop], below the floating search and chips.
 * One lambda for the sheet's life, reading both edges as state.
 */
@Composable
internal fun rememberHomeSheetShortfall(homeExpandedTop: Dp, sheetTopPx: () -> Float): () -> Int {
    val homeExpandedTopPx by rememberUpdatedState(with(LocalDensity.current) { homeExpandedTop.toPx() })
    val currentSheetTopPx by rememberUpdatedState(sheetTopPx)
    return remember { { (homeExpandedTopPx - currentSheetTopPx()).coerceAtLeast(0f).roundToInt() } }
}
