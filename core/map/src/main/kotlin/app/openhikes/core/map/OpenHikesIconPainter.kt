package app.openhikes.core.map

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.vectorResource

/**
 * A map symbol's vector icon. Read from the resources directly rather than through
 * `painterResource`, whose caches come from a window: a map drawn off screen into a picture
 * ([MapLibreTrailMapPictureRenderer]) has none.
 */
@Composable
internal fun openHikesIconPainter(@DrawableRes id: Int): Painter {
    val resources = LocalResources.current
    val vector = remember(resources, id) { ImageVector.vectorResource(theme = null, res = resources, resId = id) }
    return rememberVectorPainter(vector)
}
