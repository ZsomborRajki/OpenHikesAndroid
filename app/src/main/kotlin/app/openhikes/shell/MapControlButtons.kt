package app.openhikes.shell

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ControlTouchTarget = 48.dp

/**
 * Short vertical toolbar of secondary map controls at the top trailing edge.
 *
 * Map Modes is always offered. Make a Trail joins it on the home screen, the compass appears only
 * while the map is turned or tilted, and zoom buttons are added on wide windows, where a mouse or
 * trackpad is likely. On phones pinch and double-tap zoom the map, and the map itself offers zoom
 * as accessibility actions, so the buttons would only cover trail.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MapSecondaryToolbar(
    isMapModesOpen: Boolean,
    showTrailMakerButton: Boolean,
    showZoomButtons: Boolean,
    cameraChrome: MapCameraChromeState,
    onOpenMapModes: () -> Unit,
    onOpenTrailMaker: () -> Unit,
    onMakeTrailPositioned: (LayoutCoordinates) -> Unit,
    modifier: Modifier = Modifier
) {
    val isMapRotated by cameraChrome.isRotatedFlow.collectAsStateWithLifecycle()
    VerticalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
        modifier = modifier
    ) {
        MapModesToolbarButton(isOpen = isMapModesOpen, onClick = onOpenMapModes)
        if (showTrailMakerButton) {
            MapToolbarIconButton(
                iconRes = OpenHikesIcons.Route,
                contentDescription = stringResource(R.string.action_make_trail),
                testTag = OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON,
                onClick = onOpenTrailMaker,
                modifier = Modifier.onGloballyPositioned(onMakeTrailPositioned)
            )
        }
        if (isMapRotated) {
            MapToolbarIconButton(
                iconRes = OpenHikesIcons.Explore,
                contentDescription = stringResource(R.string.map_reset_north_description),
                testTag = OpenHikesTestTags.MAP_RESET_NORTH_BUTTON,
                onClick = cameraChrome.onResetNorth
            )
        }
        if (showZoomButtons) {
            MapZoomToolbarButtons(onZoomIn = cameraChrome.onZoomIn, onZoomOut = cameraChrome.onZoomOut)
        }
    }
}

/**
 * Primary action over the map: starts (or returns to) recording a hike. Hidden while a recording
 * is under way, when the activity capsule takes over.
 *
 * Keeps the standard 56dp floating action button size, which the Record tip's pointer offset
 * relies on. A smaller `defaultMinSize` here would override that default and shrink the button.
 */
@Composable
internal fun RecordFloatingButton(onOpenRecording: () -> Unit, modifier: Modifier = Modifier) {
    FloatingActionButton(
        onClick = onOpenRecording,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier.testTag(OpenHikesTestTags.RECORD_BUTTON)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Record),
            contentDescription = stringResource(R.string.action_record_hike)
        )
    }
}

@Composable
private fun ColumnScope.MapZoomToolbarButtons(onZoomIn: () -> Unit, onZoomOut: () -> Unit) {
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.Add,
        contentDescription = stringResource(R.string.map_zoom_in_description),
        testTag = OpenHikesTestTags.MAP_ZOOM_IN_BUTTON,
        onClick = onZoomIn
    )
    MapToolbarIconButton(
        iconRes = OpenHikesIcons.Remove,
        contentDescription = stringResource(R.string.map_zoom_out_description),
        testTag = OpenHikesTestTags.MAP_ZOOM_OUT_BUTTON,
        onClick = onZoomOut
    )
}

@Composable
private fun MapModesToolbarButton(isOpen: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.action_map_modes)
    val buttonModifier = Modifier
        .defaultMinSize(minWidth = ControlTouchTarget, minHeight = ControlTouchTarget)
        .testTag(OpenHikesTestTags.MAP_MODES_BUTTON)
    if (isOpen) {
        FilledTonalIconButton(onClick = onClick, modifier = buttonModifier) {
            Icon(painter = painterResource(OpenHikesIcons.Layers), contentDescription = label)
        }
    } else {
        IconButton(onClick = onClick, modifier = buttonModifier) {
            Icon(painter = painterResource(OpenHikesIcons.Layers), contentDescription = label)
        }
    }
}

@Composable
private fun MapToolbarIconButton(
    iconRes: Int,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .defaultMinSize(minWidth = ControlTouchTarget, minHeight = ControlTouchTarget)
            .testTag(testTag)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription
        )
    }
}
