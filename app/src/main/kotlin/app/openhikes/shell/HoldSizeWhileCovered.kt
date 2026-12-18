package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

/**
 * Lays [content] out at the size it last had while it was the top of the back stack, for as long
 * as [isCovered] says a route has been opened over it.
 *
 * The home screen is the one entry whose sheet changes size under it: on a phone the expanded
 * sheet stops below the floating search and chips, which leave as soon as a route opens, so the
 * sheet grows by their height in the same frame. The home entry is still composed then, leaving
 * in the transition or showing under a predictive Back, and measured at the taller height a list
 * scrolled to its end would scroll back to fill. That pulled-back position is what the list saves
 * as it leaves, so Back would bring the list home short of where the hiker left it. Held at its
 * own size, nothing in it is measured into a height it never has on screen. The room it leaves
 * free at the bottom is covered by the route coming in.
 */
@Composable
internal fun HoldSizeWhileCovered(isCovered: () -> Boolean, content: @Composable () -> Unit) {
    val held = remember { HeldConstraints() }
    Layout(content = content) { measurables, constraints ->
        val childConstraints = if (isCovered()) {
            held.value ?: constraints
        } else {
            constraints.also { held.value = it }
        }
        val placeables = measurables.map { it.measure(childConstraints) }
        val width = constraints.constrainWidth(placeables.maxOfOrNull { it.width } ?: 0)
        val height = constraints.constrainHeight(placeables.maxOfOrNull { it.height } ?: 0)
        layout(width, height) {
            placeables.forEach { it.place(0, 0) }
        }
    }
}

/** The constraints of the last measure as the top of the back stack; written during layout only. */
private class HeldConstraints {
    var value: Constraints? = null
}
