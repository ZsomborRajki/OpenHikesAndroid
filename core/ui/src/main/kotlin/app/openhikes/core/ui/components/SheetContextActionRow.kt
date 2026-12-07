package app.openhikes.core.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ActionRowSpacing = 8.dp

/** Default insets aligning the row with a sheet screen's 16dp content margin. */
val SheetContextActionRowPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp)

/**
 * Toggle for spoken junction warnings, offered while the hiker follows the trail on screen.
 */
@Immutable
data class JunctionWarningsAction(val isEnabled: Boolean, val onToggle: () -> Unit)

/**
 * Map actions the shell offers to whichever screen currently sits on top of the sheet.
 *
 * The shell owns what these do (launching the camera, choosing where a new place lands on the
 * map); the screen only decides where the row goes. That keeps `:feature:*` modules free of any
 * dependency on the shell while letting the actions live with the content they act on instead of
 * in a toolbar floating over the map.
 */
@Immutable
data class SheetContextActions(
    val showPhotoActions: Boolean = false,
    val onTakePhoto: () -> Unit = {},
    val onAddPhotosFromLibrary: () -> Unit = {},
    val showAddPlace: Boolean = false,
    val onAddPlace: () -> Unit = {},
    val junctionWarnings: JunctionWarningsAction? = null
) {
    val isEmpty: Boolean
        get() = !showPhotoActions && !showAddPlace && junctionWarnings == null
}

/**
 * Actions for the top screen of the sheet. Defaults to none, so previews, screenshot tests, and
 * feature tests that render a screen without the shell simply show no row.
 */
val LocalSheetContextActions = compositionLocalOf { SheetContextActions() }

/**
 * Horizontally scrolling chip row of the shell's [SheetContextActions], meant to sit directly
 * under a sheet screen's title so it stays reachable at every sheet height. Renders nothing when
 * no action applies.
 */
@Composable
fun SheetContextActionRow(modifier: Modifier = Modifier, contentPadding: PaddingValues = SheetContextActionRowPadding) {
    val actions = LocalSheetContextActions.current
    if (actions.isEmpty) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding)
    ) {
        if (actions.showPhotoActions) {
            SheetActionChip(
                iconRes = OpenHikesIcons.PhotoCamera,
                labelRes = R.string.sheet_action_take_photo,
                testTag = OpenHikesTestTags.MAP_CAMERA_BUTTON,
                onClick = actions.onTakePhoto
            )
            SheetActionChip(
                iconRes = OpenHikesIcons.PhotoLibrary,
                labelRes = R.string.sheet_action_add_photos,
                testTag = OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON,
                onClick = actions.onAddPhotosFromLibrary
            )
        }
        if (actions.showAddPlace) {
            SheetActionChip(
                iconRes = OpenHikesIcons.AddLocation,
                labelRes = R.string.sheet_action_add_place,
                testTag = OpenHikesTestTags.MAP_ADD_PLACE_BUTTON,
                onClick = actions.onAddPlace
            )
        }
        actions.junctionWarnings?.let { junctionWarnings ->
            JunctionWarningsChip(action = junctionWarnings)
        }
    }
}

@Composable
private fun SheetActionChip(iconRes: Int, labelRes: Int, testTag: String, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = { Text(text = stringResource(labelRes), maxLines = 1) },
        leadingIcon = {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(AssistChipDefaults.IconSize)
            )
        },
        modifier = Modifier.testTag(testTag)
    )
}

@Composable
private fun JunctionWarningsChip(action: JunctionWarningsAction) {
    FilterChip(
        selected = action.isEnabled,
        onClick = action.onToggle,
        label = { Text(text = stringResource(R.string.sheet_action_junction_warnings), maxLines = 1) },
        leadingIcon = {
            Icon(
                painter = painterResource(
                    if (action.isEnabled) OpenHikesIcons.VolumeUp else OpenHikesIcons.VolumeOff
                ),
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize)
            )
        },
        modifier = Modifier.testTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
    )
}
