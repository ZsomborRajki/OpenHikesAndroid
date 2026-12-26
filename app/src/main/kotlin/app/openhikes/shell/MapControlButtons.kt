package app.openhikes.shell

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.R
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlBorder
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.MapControlButton
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow

internal val MapActionSize = 48.dp
private val ToolbarElevation = 1.dp
private val RecordProgressSize = 24.dp
private val RecordProgressStroke = 3.dp

/**
 * Short vertical toolbar of secondary map controls at the top trailing edge.
 *
 * Map Modes is always offered. The compass appears only while the map is turned or tilted, its
 * needle pointing north, and zoom buttons are added on wide windows, where a mouse or trackpad is
 * likely. On phones, pinch and double-tap zoom the map, and the map offers zoom as accessibility
 * actions, so buttons would only cover trail.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MapSecondaryToolbar(
    isMapModesOpen: Boolean,
    showZoomButtons: Boolean,
    cameraChrome: MapCameraChromeState,
    onOpenMapModes: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isMapRotated by cameraChrome.isRotatedFlow.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    // On a north-up phone Map Modes stands alone in a 40dp circle.
    if (!isMapRotated && !showZoomButtons) {
        MapControlButton(
            onClick = onOpenMapModes,
            containerColor = if (isMapModesOpen) colors.secondaryContainer else colors.mapControlSurface,
            contentColor = if (isMapModesOpen) colors.onSecondaryContainer else colors.onSurface,
            shadowElevation = ToolbarElevation,
            modifier = modifier.testTag(OpenHikesTestTags.MAP_MODES_BUTTON)
        ) { MapModesIcon(modifier = Modifier.padding(8.dp)) }
        return
    }
    val border = colors.mapControlBorder
    VerticalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = colors.mapControlSurface
        ),
        contentPadding = PaddingValues(0.dp),
        expandedShadowElevation = ToolbarElevation,
        modifier = modifier
            .width(MapActionSize)
            .then(if (border == null) Modifier else Modifier.border(border, FloatingToolbarDefaults.ContainerShape))
    ) {
        MapModesToolbarButton(isOpen = isMapModesOpen, onClick = onOpenMapModes)
        if (isMapRotated) {
            MapCompassButton(bearingFlow = cameraChrome.bearingFlow, onResetNorth = cameraChrome.onResetNorth)
        }
        if (showZoomButtons) {
            MapZoomToolbarButtons(onZoomIn = cameraChrome.onZoomIn, onZoomOut = cameraChrome.onZoomOut)
        }
    }
}

/** The right-hand map buttons share a full-size painted target, shape and shadow. */
@Composable
internal fun MapFloatingActionButton(
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    FloatingActionButton(
        onClick = onClick,
        containerColor = containerColor,
        contentColor = contentColor,
        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp),
        modifier = modifier.size(MapActionSize),
        content = content
    )
}

/** A fork on the trail. A failed voice leaves warnings selected so a tap still turns them off. */
@Composable
internal fun JunctionWarningsButton(
    isOn: Boolean,
    speechStatus: JunctionSpeechStatus,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val unavailable = isOn && speechStatus.isUnavailable
    val unavailableLabel = stringResource(CoreUiR.string.sheet_action_junction_warnings_unavailable_state)
    MapFloatingActionButton(
        onClick = onToggle,
        containerColor = when {
            unavailable -> colors.errorContainer
            isOn -> colors.primary
            else -> colors.mapControlSurface
        },
        contentColor = when {
            unavailable -> colors.onErrorContainer
            isOn -> colors.onPrimary
            else -> colors.onSurface
        },
        modifier = modifier
            .semantics {
                selected = isOn
                if (unavailable) stateDescription = unavailableLabel
            }
            .testTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
    ) {
        Icon(
            painter = painterResource(if (unavailable) OpenHikesIcons.Warning else OpenHikesIcons.PoiJunction),
            contentDescription = stringResource(CoreUiR.string.sheet_action_junction_warnings)
        )
    }
}

/**
 * The home map alone offers this button to start recording a hike. Hidden while a recording
 * is under way, when the activity capsule takes over. Tapped before the launch knows what the last
 * one left open, it shows that it is working, and says so, until the tap can be acted on.
 */
@Composable
internal fun RecordFloatingButton(
    isWaitingFlow: StateFlow<Boolean>,
    onOpenRecording: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isWaiting by isWaitingFlow.collectAsStateWithLifecycle()
    val label = stringResource(R.string.action_record_hike)
    val waitingState = stringResource(CoreUiR.string.offline_download_status_checking)
    MapFloatingActionButton(
        onClick = onOpenRecording,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier
            .semantics { if (isWaiting) stateDescription = waitingState }
            .testTag(OpenHikesTestTags.RECORD_BUTTON)
    ) {
        if (isWaiting) {
            CircularProgressIndicator(
                color = LocalContentColor.current,
                strokeWidth = RecordProgressStroke,
                modifier = Modifier
                    .size(RecordProgressSize)
                    .clearAndSetSemantics { contentDescription = label }
            )
        } else {
            Icon(painter = painterResource(OpenHikesIcons.Record), contentDescription = label)
        }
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
    val buttonModifier = Modifier.size(MapActionSize).testTag(OpenHikesTestTags.MAP_MODES_BUTTON)
    if (isOpen) {
        FilledTonalIconButton(onClick = onClick, modifier = buttonModifier) { MapModesIcon() }
    } else {
        IconButton(onClick = onClick, modifier = buttonModifier) { MapModesIcon() }
    }
}

@Composable
private fun MapModesIcon(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(OpenHikesIcons.Layers),
        contentDescription = stringResource(R.string.action_map_modes),
        modifier = modifier
    )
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
            .defaultMinSize(minWidth = MapActionSize, minHeight = MapActionSize)
            .testTag(testTag)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription
        )
    }
}
