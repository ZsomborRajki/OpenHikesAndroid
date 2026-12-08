package app.openhikes.shell

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.model.CompassPoint
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow

private val CompassTouchTarget = 48.dp
private val CompassNeedleSize = 24.dp
private const val NEEDLE_HALF_WIDTH_FRACTION = 0.2f
private const val NEEDLE_TIP_INSET_FRACTION = 0.04f

/**
 * Fixed red for the needle's north half: a compass convention hikers read at a glance, kept the
 * same on every map style and theme like the location dot's blue.
 */
private val CompassNorthRed = Color(0xFFD93025)

/**
 * The compass in the secondary toolbar: a needle that keeps pointing north as the map turns, and
 * turns the map back north-up when tapped.
 *
 * The needle follows [bearingFlow], which changes on every camera frame while the map rotates. It
 * is read only while drawing, so rotating the map redraws the needle without recomposing anything.
 * TalkBack hears which way the top of the map faces, in eight points; that recomposes this button
 * alone, and only when the map turns into another point.
 */
@Composable
internal fun MapCompassButton(bearingFlow: StateFlow<Double>, onResetNorth: () -> Unit, modifier: Modifier = Modifier) {
    val bearing = bearingFlow.collectAsStateWithLifecycle()
    val facing by remember(bearing) { derivedStateOf { CompassPoint.facing(bearing.value) } }
    val description = stringResource(R.string.map_reset_north_description)
    val facingLabel = stringResource(R.string.map_compass_facing, stringResource(facing.labelRes()))
    IconButton(
        onClick = onResetNorth,
        modifier = modifier
            .defaultMinSize(minWidth = CompassTouchTarget, minHeight = CompassTouchTarget)
            .semantics {
                contentDescription = description
                stateDescription = facingLabel
            }
            .testTag(OpenHikesTestTags.MAP_RESET_NORTH_BUTTON)
    ) {
        CompassNeedle(bearing = bearing)
    }
}

/** Degrees to turn the needle so it points north on a map turned to [bearingDegrees]. */
internal fun compassNeedleRotation(bearingDegrees: Double): Float =
    if (bearingDegrees.isFinite()) -bearingDegrees.toFloat() else 0f

@Composable
private fun CompassNeedle(bearing: State<Double>) {
    val southColor = MaterialTheme.colorScheme.onSurfaceVariant
    Spacer(
        modifier = Modifier
            .size(CompassNeedleSize)
            .graphicsLayer { rotationZ = compassNeedleRotation(bearing.value) }
            .drawWithCache {
                val halfWidth = size.width * NEEDLE_HALF_WIDTH_FRACTION
                val inset = size.height * NEEDLE_TIP_INSET_FRACTION
                val center = Offset(size.width / 2f, size.height / 2f)
                val north = Path().apply {
                    moveTo(center.x, inset)
                    lineTo(center.x + halfWidth, center.y)
                    lineTo(center.x - halfWidth, center.y)
                    close()
                }
                val south = Path().apply {
                    moveTo(center.x, size.height - inset)
                    lineTo(center.x - halfWidth, center.y)
                    lineTo(center.x + halfWidth, center.y)
                    close()
                }
                onDrawBehind {
                    drawPath(path = north, color = CompassNorthRed)
                    drawPath(path = south, color = southColor)
                }
            }
    )
}

private fun CompassPoint.labelRes(): Int = when (this) {
    CompassPoint.NORTH -> R.string.map_compass_north
    CompassPoint.NORTHEAST -> R.string.map_compass_northeast
    CompassPoint.EAST -> R.string.map_compass_east
    CompassPoint.SOUTHEAST -> R.string.map_compass_southeast
    CompassPoint.SOUTH -> R.string.map_compass_south
    CompassPoint.SOUTHWEST -> R.string.map_compass_southwest
    CompassPoint.WEST -> R.string.map_compass_west
    CompassPoint.NORTHWEST -> R.string.map_compass_northwest
}
