package app.openhikes.core.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.ui.R
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val ActionRowSpacing = 8.dp
private val NoticeSpacing = 4.dp
private val NoticeCornerRadius = 12.dp
private val NoticeIconSize = 18.dp
private val NoticeHorizontalPadding = 12.dp
private val NoticeVerticalPadding = 6.dp
private const val ACCESSIBILITY_FONT_SCALE_THRESHOLD = 1.5f

/** Chips are 32dp tall by default; hikers tap these with gloves, on the move. */
private val ActionChipMinHeight = 48.dp

/** Default insets aligning the row with a sheet screen's 16dp content margin. */
val SheetContextActionRowPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 4.dp)

/**
 * Toggle for spoken junction warnings, offered while the hiker follows the trail on screen.
 */
@Immutable
data class JunctionWarningsAction(
    val isEnabled: Boolean,
    val onToggle: () -> Unit,
    val speechStatus: JunctionSpeechStatus = JunctionSpeechStatus.IDLE,
    val onRetrySpeech: () -> Unit = {},
    val coverage: TrailJunctionCoverage = TrailJunctionCoverage.UNKNOWN
) {
    /**
     * The note saying junctions will go unannounced for want of trail data, while warnings are on
     * and the voice works: without it a hiker would take silence for a trail with no forks.
     */
    val coverageNoticeRes: Int?
        get() = when {
            !isEnabled || speechStatus.isUnavailable -> null
            coverage == TrailJunctionCoverage.NONE -> R.string.sheet_action_junction_warnings_no_trail_data
            coverage == TrailJunctionCoverage.PARTIAL -> R.string.sheet_action_junction_warnings_partial_trail_data
            else -> null
        }
}

/**
 * Map-related actions a sheet screen offers for the hike it shows: capturing or adding photos,
 * adding a place, toggling junction warnings on a followed trail, and offering Auto-Pause's
 * motion sensors to a recording that may not read them yet.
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
    val junctionWarnings: JunctionWarningsAction? = null,
    val showMotionSensors: Boolean = false,
    val onMotionSensors: () -> Unit = {}
) {
    val isEmpty: Boolean
        get() = !showPhotoActions && !showAddPlace && junctionWarnings == null && !showMotionSensors
}

/**
 * Horizontally scrolling chip row of [actions]. Over the map, give the chips an opaque surface,
 * leave pans past the last chip to the map and keep multiline notices in the sheet.
 */
@Composable
fun SheetContextActionRow(
    actions: SheetContextActions,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = SheetContextActionRowPadding,
    floatsOverMap: Boolean = false
) {
    if (actions.isEmpty) return
    val chipColor = if (floatsOverMap) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(contentPadding)
        ) {
            if (actions.showPhotoActions) {
                SheetActionChip(
                    containerColor = chipColor,
                    iconRes = OpenHikesIcons.PhotoCamera,
                    labelRes = R.string.sheet_action_take_photo,
                    testTag = OpenHikesTestTags.MAP_CAMERA_BUTTON,
                    onClick = actions.onTakePhoto
                )
                SheetActionChip(
                    containerColor = chipColor,
                    iconRes = OpenHikesIcons.PhotoLibrary,
                    labelRes = R.string.sheet_action_add_photos,
                    testTag = OpenHikesTestTags.MAP_PHOTO_LIBRARY_BUTTON,
                    onClick = actions.onAddPhotosFromLibrary
                )
            }
            if (actions.showAddPlace) {
                SheetActionChip(
                    containerColor = chipColor,
                    iconRes = OpenHikesIcons.AddLocation,
                    labelRes = R.string.sheet_action_add_place,
                    testTag = OpenHikesTestTags.MAP_ADD_PLACE_BUTTON,
                    onClick = actions.onAddPlace
                )
            }
            actions.junctionWarnings?.let { action ->
                JunctionWarningsChip(action = action, containerColor = chipColor)
            }
            if (actions.showMotionSensors) {
                SheetActionChip(
                    containerColor = chipColor,
                    iconRes = OpenHikesIcons.DirectionsWalk,
                    labelRes = R.string.motion_sensors_action,
                    testTag = OpenHikesTestTags.MOTION_SENSORS_CHIP,
                    onClick = actions.onMotionSensors
                )
            }
        }
        if (!floatsOverMap) {
            actions.junctionWarnings?.let { JunctionWarningsNotice(action = it, contentPadding = contentPadding) }
        }
    }
}

/** What stands between the hiker and a spoken warning: no voice, or no trail data to read forks from. */
@Composable
fun JunctionWarningsNotice(
    action: JunctionWarningsAction,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = SheetContextActionRowPadding
) {
    val layoutDirection = LocalLayoutDirection.current
    val padding = modifier.padding(
        start = contentPadding.calculateStartPadding(layoutDirection),
        end = contentPadding.calculateEndPadding(layoutDirection),
        top = NoticeSpacing,
        bottom = contentPadding.calculateBottomPadding()
    )
    if (action.isEnabled && action.speechStatus.isUnavailable) {
        JunctionSpeechUnavailableNotice(
            status = action.speechStatus,
            onRetry = action.onRetrySpeech,
            modifier = padding
        )
    } else {
        action.coverageNoticeRes?.let { messageRes ->
            JunctionCoverageNotice(messageRes = messageRes, modifier = padding)
        }
    }
}

@Composable
private fun JunctionCoverageNotice(messageRes: Int, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Info),
                contentDescription = null,
                modifier = Modifier.size(NoticeIconSize)
            )
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .testTag(OpenHikesTestTags.MAP_JUNCTION_COVERAGE_NOTICE)
            )
        }
    }
}

@Composable
private fun SheetActionChip(iconRes: Int, labelRes: Int, testTag: String, containerColor: Color, onClick: () -> Unit) {
    AssistChip(
        colors = AssistChipDefaults.assistChipColors(containerColor = containerColor),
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

@Composable
private fun JunctionWarningsChip(action: JunctionWarningsAction, containerColor: Color) {
    val isUnavailable = action.isEnabled && action.speechStatus.isUnavailable
    val unavailableState = stringResource(R.string.sheet_action_junction_warnings_unavailable_state)
    val iconRes = when {
        isUnavailable -> OpenHikesIcons.Warning
        action.isEnabled -> OpenHikesIcons.VolumeUp
        else -> OpenHikesIcons.VolumeOff
    }
    val colors = if (isUnavailable) {
        FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onErrorContainer
        )
    } else {
        FilterChipDefaults.filterChipColors(containerColor = containerColor)
    }
    FilterChip(
        selected = action.isEnabled,
        onClick = action.onToggle,
        colors = colors,
        label = { Text(text = stringResource(R.string.sheet_action_junction_warnings), maxLines = 1) },
        leadingIcon = {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(FilterChipDefaults.IconSize)
            )
        },
        modifier = Modifier
            .defaultMinSize(minHeight = ActionChipMinHeight)
            .then(
                if (isUnavailable) {
                    Modifier.semantics { stateDescription = unavailableState }
                } else {
                    Modifier
                }
            )
            .testTag(OpenHikesTestTags.MAP_JUNCTION_WARNINGS_BUTTON)
    )
}

@Composable
private fun JunctionSpeechUnavailableNotice(
    status: JunctionSpeechStatus,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val messageRes = if (status == JunctionSpeechStatus.UNSUPPORTED_LANGUAGE) {
        R.string.sheet_action_junction_warnings_unavailable_language
    } else {
        R.string.sheet_action_junction_warnings_unavailable_failed
    }
    val showRetry = status == JunctionSpeechStatus.FAILED
    val isLargeFont = LocalDensity.current.fontScale >= ACCESSIBILITY_FONT_SCALE_THRESHOLD

    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
    ) {
        if (isLargeFont && showRetry) {
            Column(
                modifier = Modifier.padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding),
                verticalArrangement = Arrangement.spacedBy(NoticeSpacing)
            ) {
                JunctionSpeechNoticeContent(messageRes = messageRes, modifier = Modifier.fillMaxWidth())
                JunctionSpeechRetryButton(onRetry = onRetry, modifier = Modifier.align(Alignment.End))
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NoticeHorizontalPadding, vertical = NoticeVerticalPadding)
            ) {
                JunctionSpeechNoticeContent(messageRes = messageRes, modifier = Modifier.weight(1f))
                if (showRetry) {
                    JunctionSpeechRetryButton(onRetry = onRetry)
                }
            }
        }
    }
}

@Composable
private fun JunctionSpeechNoticeContent(messageRes: Int, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ActionRowSpacing),
        modifier = modifier
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Warning),
            contentDescription = null,
            modifier = Modifier.size(NoticeIconSize)
        )
        Text(
            text = stringResource(messageRes),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .weight(1f)
                .testTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_UNAVAILABLE)
        )
    }
}

@Composable
private fun JunctionSpeechRetryButton(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onRetry,
        modifier = modifier
            .defaultMinSize(minHeight = ActionChipMinHeight)
            .testTag(OpenHikesTestTags.MAP_JUNCTION_SPEECH_RETRY)
    ) {
        Text(
            text = stringResource(R.string.sheet_action_junction_warnings_retry),
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
