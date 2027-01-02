package app.openhikes.feature.community

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.openhikes.core.ui.components.LocalSheetHidesCutRows

/** More than the lowered sheet gives the list at the largest text size (98dp), and less than half height does. */
private val LoweredListMaxHeight = 120.dp
private const val LOWERED_HEADING_LINES = 2

/**
 * How many lines the area's name may take: two while large text leaves the lowered sheet no room for a
 * third, which would be cut through its letters, and as many as it needs once the sheet is raised.
 */
@Composable
internal fun headingMaxLines(listState: LazyListState): Int {
    if (!LocalSheetHidesCutRows.current) return Int.MAX_VALUE
    val loweredHeight = with(LocalDensity.current) { LoweredListMaxHeight.roundToPx() }
    val isLowered by remember(listState, loweredHeight) {
        derivedStateOf { listState.layoutInfo.viewportSize.height <= loweredHeight }
    }
    return if (isLowered) LOWERED_HEADING_LINES else Int.MAX_VALUE
}
