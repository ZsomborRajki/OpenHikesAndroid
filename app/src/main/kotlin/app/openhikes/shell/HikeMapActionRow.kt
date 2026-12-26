package app.openhikes.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.openhikes.core.ui.components.SheetContextActionRow
import app.openhikes.core.ui.navigation.HikeDetailMapActions

/** Read the entry's callbacks here, so changes to the hike’s actions redraw only the row. */
@Composable
internal fun HikeMapActionRow(
    host: HikeDetailMapActions,
    onExtentChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    val actions = host.actions ?: return
    val density = LocalDensity.current
    Box(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .onSizeChanged { size -> onExtentChanged(with(density) { size.height.toDp() }) }
    ) {
        SheetContextActionRow(
            actions = actions,
            floatsOverMap = true,
            contentPadding = HomeChipRowOverMapPadding
        )
    }
}
