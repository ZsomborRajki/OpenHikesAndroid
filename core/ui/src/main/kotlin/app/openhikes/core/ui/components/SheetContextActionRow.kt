package app.openhikes.core.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.designsystem.theme.mapControlBorder
import app.openhikes.core.designsystem.theme.mapControlSurface
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ActionRowSpacing = 8.dp

/**
 * Over the map the painted chip fills its whole touch target, since the map wins every tap beside
 * it. Hikers tap these with gloves, on the move.
 */
private val ActionChipMinHeight = 48.dp

/** Less above and below than a button's own, so large text does not take the row from a short window. */
private val SheetButtonContentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp)
private val MapChipElevation = 2.dp
private val MapChipContentPadding = PaddingValues(horizontal = 12.dp)

/** Default insets aligning the row with a sheet screen's 16dp content margin. */
val SheetContextActionRowPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp)

/**
 * Map-related actions a sheet screen offers for the hike it shows: capturing or adding photos,
 * adding a place, and offering Auto-Pause's motion sensors to a recording that may not read them yet.
 *
 * Each screen builds this from its own state and forwards the callbacks to its ViewModel.
 */
@Immutable
data class SheetContextActions(
    val showPhotoActions: Boolean = false,
    val onTakePhoto: () -> Unit = {},
    val onAddPhotosFromLibrary: () -> Unit = {},
    val showAddPlace: Boolean = false,
    val onAddPlace: () -> Unit = {},
    val showMotionSensors: Boolean = false,
    val onMotionSensors: () -> Unit = {}
) {
    val isEmpty: Boolean
        get() = !showPhotoActions && !showAddPlace && !showMotionSensors
}

/**
 * Horizontally scrolling row of [actions]: tonal buttons in a sheet, and over the map opaque pills
 * like the home chips, which leave pans past the last one to the map.
 */
@Composable
fun SheetContextActionRow(
    actions: SheetContextActions,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = SheetContextActionRowPadding,
    floatsOverMap: Boolean = false
) {
    if (actions.isEmpty) return
    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(contentPadding)
        ) {
            if (actions.showPhotoActions) {
                SheetActionChip(
                    floatsOverMap = floatsOverMap,
                    iconRes = OpenHikesIcons.PhotoCamera,
                    labelRes = R.string.sheet_action_take_photo,
                    testTag = OpenHikesTestTags.MAP_CAMERA_BUTTON,
                    onClick = actions.onTakePhoto
                )
                SheetActionChip(
                    floatsOverMap = floatsOverMap,
                    iconRes = OpenHikesIcons.PhotoLibrary,
                    labelRes = R.string.sheet_action_add_photos,
                    testTag = OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON,
                    onClick = actions.onAddPhotosFromLibrary
                )
            }
            if (actions.showAddPlace) {
                SheetActionChip(
                    floatsOverMap = floatsOverMap,
                    iconRes = OpenHikesIcons.AddLocation,
                    labelRes = R.string.sheet_action_add_place,
                    testTag = OpenHikesTestTags.MAP_ADD_PLACE_BUTTON,
                    onClick = actions.onAddPlace
                )
            }
            if (actions.showMotionSensors) {
                SheetActionChip(
                    floatsOverMap = floatsOverMap,
                    iconRes = OpenHikesIcons.DirectionsWalk,
                    labelRes = R.string.motion_sensors_action,
                    testTag = OpenHikesTestTags.MOTION_SENSORS_CHIP,
                    onClick = actions.onMotionSensors
                )
            }
        }
    }
}

@Composable
private fun SheetActionChip(iconRes: Int, labelRes: Int, testTag: String, floatsOverMap: Boolean, onClick: () -> Unit) {
    if (!floatsOverMap) {
        FilledTonalButton(
            onClick = onClick,
            contentPadding = SheetButtonContentPadding,
            modifier = Modifier.testTag(testTag)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
            Text(text = stringResource(labelRes), maxLines = 1)
        }
        return
    }
    AssistChip(
        shape = CircleShape,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = MaterialTheme.colorScheme.mapControlSurface,
            leadingIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        border = MaterialTheme.colorScheme.mapControlBorder,
        elevation = AssistChipDefaults.assistChipElevation(elevation = MapChipElevation),
        contentPadding = MapChipContentPadding,
        onClick = onClick,
        label = { Text(text = stringResource(labelRes), maxLines = 1) },
        leadingIcon = {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize)
            )
        },
        modifier = Modifier
            .defaultMinSize(minHeight = ActionChipMinHeight)
            .testTag(testTag)
    )
}
