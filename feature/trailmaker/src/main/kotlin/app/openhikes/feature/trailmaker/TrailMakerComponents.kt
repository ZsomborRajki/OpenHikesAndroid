package app.openhikes.feature.trailmaker

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.TrailLegSnap
import app.openhikes.core.model.TrailStopRole
import app.openhikes.core.model.TrailTravelMode
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val CardCornerRadius = 20.dp
private val CardPadding = 16.dp
private val RailWidth = 24.dp
private val RailSpacing = 12.dp
private val RowMinHeight = 52.dp
private val TouchTarget = 48.dp
private val SmallIconSize = 18.dp
private val DotRadiusDp = 5.5.dp
private val StemStrokeDp = 2.dp
private val DashOnDp = 3.dp
private val DashOffDp = 4.dp
private val RowVerticalPadding = 8.dp
private val FooterTopPadding = 8.dp
private val NoticeSpacing = 6.dp
private val ModeLabelSpacing = 8.dp

/**
 * The travel modes Trail Maker offers ([TrailTravelMode.offered]), one segment each, drawn by its
 * symbol with its word beside it and spoken by that word. Two small walking figures, one with a
 * pole, do not say at a glance which keeps to the trail and which to streets, so the word shows
 * too (iOS shows the symbol alone, in a row of four). A selectable group, so TalkBack places each
 * segment in the row ("1 of 2") as it reads it.
 */
@Composable
internal fun TrailTravelModeBar(
    selectedMode: TrailTravelMode?,
    enabled: Boolean,
    onSelectMode: (TrailTravelMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val modes = TrailTravelMode.offered
    // A word that wraps at a large text size makes its segment taller; the row takes the tallest
    // segment's height and every segment fills it, so the row keeps one outline.
    SingleChoiceSegmentedButtonRow(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .testTag(OpenHikesTestTags.TRAIL_DRAFT_MODE)
    ) {
        modes.forEachIndexed { index, mode ->
            val label = travelModeLabel(mode)
            val iconRes = travelModeIcon(mode)
            SegmentedButton(
                selected = mode == selectedMode,
                onClick = { onSelectMode(mode) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                icon = {},
                modifier = Modifier
                    .fillMaxHeight()
                    .defaultMinSize(minHeight = TouchTarget)
                    .semantics { contentDescription = label }
                    .testTag(OpenHikesTestTags.trailDraftMode(mode.id))
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ModeLabelSpacing)
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null
                    )
                    // The segment already says its word to TalkBack, so the visible copy stays silent.
                    Text(
                        text = label,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clearAndSetSemantics {}
                    )
                }
            }
        }
    }
}

@Composable
internal fun TrailRouteCard(
    uiState: TrailMakerUiState,
    onAction: (TrailMakerAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val editingEnabled = uiState.isEditingEnabled
    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(CardPadding)) {
            RouteHeaderRow(
                distanceMeters = uiState.distanceMeters,
                travelTimeSeconds = uiState.travelTimeSeconds,
                elevationSummary = uiState.elevationSummary,
                isMeasuringElevation = uiState.isMeasuringElevation,
                distanceUnit = uiState.distanceUnit
            )
            Spacer(modifier = Modifier.height(RowVerticalPadding))
            uiState.rows.forEachIndexed { index, row ->
                TrailStopListRow(
                    row = row,
                    totalRows = uiState.rows.size,
                    hasAddStopRow = uiState.canBeSaved,
                    distanceUnit = uiState.distanceUnit,
                    enabled = editingEnabled,
                    onClick = { onAction(TrailMakerAction.OpenStopSearch(searchTargetForRow(row, index))) },
                    onMoveUp = row.waypointId?.let { id -> { onAction(TrailMakerAction.MoveStop(id, -1)) } },
                    onMoveDown = row.waypointId?.let { id -> { onAction(TrailMakerAction.MoveStop(id, 1)) } },
                    onDelete = row.waypointId?.let { id -> { onAction(TrailMakerAction.DeleteStop(id)) } }
                )
            }
            uiState.returnRow?.let { returnRow ->
                TrailReturnRow(
                    state = returnRow,
                    distanceUnit = uiState.distanceUnit,
                    enabled = editingEnabled,
                    onSetReturnsToStart = { onAction(TrailMakerAction.SetReturnsToStart(it)) }
                )
            }
            if (uiState.canBeSaved) {
                TrailAddStopRow(
                    enabled = editingEnabled,
                    onClick = { onAction(TrailMakerAction.OpenStopSearch(TrailStopSearchTarget.NewStop)) }
                )
            }
            if (uiState.hasRetryableLegs) {
                TrailRetryRoutingButton(
                    enabled = editingEnabled,
                    onClick = { onAction(TrailMakerAction.RetryRefusedLegs) }
                )
            }
            TrailRouteFooter(
                showEmptyHint = !uiState.canBeSaved && !uiState.drawing,
                worstLegSnap = uiState.worstLegSnap,
                fromOfflineMaps = uiState.followsPathsFromOfflineMaps
            )
        }
    }
}

private fun searchTargetForRow(row: TrailStopRowItem, index: Int): TrailStopSearchTarget = if (row.isOpen) {
    TrailStopSearchTarget.Open(if (index == 0) TrailStopRole.Start else TrailStopRole.End)
} else {
    TrailStopSearchTarget.Existing(
        waypointId = requireNotNull(row.waypointId),
        role = row.role
    )
}

@Composable
private fun TrailRetryRoutingButton(enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = RowVerticalPadding)
            .defaultMinSize(minHeight = TouchTarget)
            .testTag(OpenHikesTestTags.TRAIL_DRAFT_RETRY)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Refresh),
            contentDescription = null,
            modifier = Modifier.size(SmallIconSize)
        )
        Spacer(modifier = Modifier.width(RowVerticalPadding))
        Text(text = stringResource(R.string.trail_draft_try_again))
    }
}

@Composable
@Suppress("LongParameterList")
private fun TrailStopListRow(
    row: TrailStopRowItem,
    totalRows: Int,
    hasAddStopRow: Boolean,
    distanceUnit: DistanceUnit,
    enabled: Boolean,
    onClick: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val stopLine = rememberTrailStopLine(distanceUnit)
    val headingText = when {
        row.isOpen && row.position == 0 -> stringResource(R.string.trail_stop_choose_start)
        row.isOpen -> stringResource(R.string.trail_stop_choose_destination)
        else -> stopLine.heading(row.name, row.heightMeters, row.role)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StopRailIndicator(
            drawTopStem = row.position > 0,
            drawBottomStem = row.position < totalRows - 1 || hasAddStopRow,
            isFilledDot = !row.isOpen && (row.role == TrailStopRole.Start || row.role == TrailStopRole.End),
            isOpen = row.isOpen
        )
        Spacer(modifier = Modifier.width(RailSpacing))
        TrailStopRowBody(
            row = row,
            headingText = headingText,
            stopLine = stopLine,
            enabled = enabled,
            onClick = onClick,
            onMoveUp = onMoveUp,
            onMoveDown = onMoveDown,
            modifier = Modifier.weight(1f)
        )
        val pointNum = row.pointNumber
        if (!row.isOpen && pointNum != null) {
            StopTrailingControls(
                pointNumber = pointNum,
                stopTitle = headingText,
                enabled = enabled,
                canMoveUp = row.canMoveUp,
                canMoveDown = row.canMoveDown,
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
                onDelete = onDelete
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun TrailStopRowBody(
    row: TrailStopRowItem,
    headingText: String,
    stopLine: TrailStopLine,
    enabled: Boolean,
    onClick: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val subtitle = if (row.isOpen) null else stopLine.detail(row.name, row.heightMeters, row.role, row.distanceMeters)
    val spokenDetail = if (row.isOpen) {
        emptyList()
    } else {
        stopLine.spokenDetail(row.name, row.heightMeters, row.role, row.distanceMeters)
    }
    val spokenState = (spokenDetail + listOfNotNull(row.arrivingSnap?.let { legNoticeText(it) }))
        .joinToString(", ")
    val a11yActions = if (enabled) {
        stopRowReorderActions(
            row = row,
            moveUpLabel = stringResource(R.string.trail_stop_move_up),
            moveDownLabel = stringResource(R.string.trail_stop_move_down),
            onMoveUp = onMoveUp,
            onMoveDown = onMoveDown
        )
    } else {
        emptyList()
    }

    Row(
        modifier = modifier
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = RowVerticalPadding)
            .semantics(mergeDescendants = true) {
                if (spokenState.isNotEmpty()) stateDescription = spokenState
                if (a11yActions.isNotEmpty()) customActions = a11yActions
            }
            .testTag(stopRowTag(row)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrailStopRowText(
            headingText = headingText,
            subtitle = subtitle,
            isOpen = row.isOpen,
            modifier = Modifier.weight(1f)
        )
        if (row.arrivingSnap?.isWarning == true) {
            Icon(
                painter = painterResource(OpenHikesIcons.Warning),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(SmallIconSize)
            )
        }
    }
}

@Composable
private fun TrailStopRowText(headingText: String, subtitle: String?, isOpen: Boolean, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = headingText,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isOpen) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (subtitle != null) {
            // Two lines, so a stop's height and how far along it is still fit at large text. TalkBack
            // hears the same facts once, in the row's state, with the height's unit said in full.
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {}
            )
        }
    }
}

private fun stopRowTag(row: TrailStopRowItem): String = when {
    row.isOpen && row.position == 0 -> OpenHikesTestTags.TRAIL_DRAFT_OPEN_START
    row.isOpen -> OpenHikesTestTags.TRAIL_DRAFT_OPEN_DESTINATION
    else -> OpenHikesTestTags.trailDraftPoint(requireNotNull(row.pointNumber))
}

private fun stopRowReorderActions(
    row: TrailStopRowItem,
    moveUpLabel: String,
    moveDownLabel: String,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?
): List<CustomAccessibilityAction> = buildList {
    if (row.canMoveUp && onMoveUp != null) {
        add(
            CustomAccessibilityAction(moveUpLabel) {
                onMoveUp()
                true
            }
        )
    }
    if (row.canMoveDown && onMoveDown != null) {
        add(
            CustomAccessibilityAction(moveDownLabel) {
                onMoveDown()
                true
            }
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun StopTrailingControls(
    pointNumber: Int,
    stopTitle: String,
    enabled: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    if (canMoveUp && onMoveUp != null) {
        IconButton(
            onClick = onMoveUp,
            enabled = enabled,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.trailDraftPointMoveUp(pointNumber))
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowUpward),
                contentDescription = stringResource(R.string.trail_stop_move_up),
                modifier = Modifier.size(SmallIconSize)
            )
        }
    }
    if (canMoveDown && onMoveDown != null) {
        IconButton(
            onClick = onMoveDown,
            enabled = enabled,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.trailDraftPointMoveDown(pointNumber))
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.ArrowDownward),
                contentDescription = stringResource(R.string.trail_stop_move_down),
                modifier = Modifier.size(SmallIconSize)
            )
        }
    }
    if (onDelete != null) {
        IconButton(
            onClick = onDelete,
            enabled = enabled,
            modifier = Modifier
                .defaultMinSize(minWidth = TouchTarget, minHeight = TouchTarget)
                .testTag(OpenHikesTestTags.trailDraftPointDelete(pointNumber))
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Delete),
                contentDescription = stringResource(R.string.trail_stop_delete_description, stopTitle),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(SmallIconSize)
            )
        }
    }
}

@Composable
private fun StopRailIndicator(drawTopStem: Boolean, drawBottomStem: Boolean, isFilledDot: Boolean, isOpen: Boolean) {
    val dotColor = if (isOpen) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary
    val stemColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        modifier = Modifier
            .width(RailWidth)
            .height(RowMinHeight)
    ) {
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        val radius = DotRadiusDp.toPx()
        val dash = PathEffect.dashPathEffect(floatArrayOf(DashOnDp.toPx(), DashOffDp.toPx()), 0f)
        val strokeWidth = StemStrokeDp.toPx()
        if (drawTopStem) {
            drawLine(
                color = stemColor,
                start = Offset(centerX, 0f),
                end = Offset(centerX, (centerY - radius - strokeWidth).coerceAtLeast(0f)),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
                pathEffect = dash
            )
        }
        if (drawBottomStem) {
            drawLine(
                color = stemColor,
                start = Offset(centerX, (centerY + radius + strokeWidth).coerceAtMost(size.height)),
                end = Offset(centerX, size.height),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
                pathEffect = dash
            )
        }
        if (isFilledDot) {
            drawCircle(color = dotColor, radius = radius, center = Offset(centerX, centerY))
        } else {
            drawCircle(
                color = dotColor,
                radius = radius,
                center = Offset(centerX, centerY),
                style = Stroke(width = strokeWidth)
            )
        }
    }
}

@Composable
private fun TrailAddStopRow(enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = RowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.TRAIL_DRAFT_ADD_STOP),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(RailWidth)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Add),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(SmallIconSize)
            )
        }
        Spacer(modifier = Modifier.width(RailSpacing))
        Text(
            text = stringResource(R.string.trail_stop_add),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun TrailRouteFooter(showEmptyHint: Boolean, worstLegSnap: TrailLegSnap?, fromOfflineMaps: Boolean) {
    val noticeText = worstLegSnap?.let { legNoticeText(it) }
    if (!showEmptyHint && noticeText == null && !fromOfflineMaps) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = FooterTopPadding),
        verticalArrangement = Arrangement.spacedBy(NoticeSpacing)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (showEmptyHint) {
            Text(
                text = stringResource(R.string.trail_draft_empty_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(OpenHikesTestTags.TRAIL_DRAFT_EMPTY)
            )
        }
        if (fromOfflineMaps) OfflinePathsNotice()
        if (noticeText != null) {
            val isWarning = worstLegSnap.isWarning
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NoticeSpacing)
            ) {
                Icon(
                    painter = painterResource(
                        if (isWarning) OpenHikesIcons.Warning else OpenHikesIcons.Info
                    ),
                    contentDescription = null,
                    tint = if (isWarning) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(SmallIconSize)
                )
                Text(
                    text = noticeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isWarning) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

/**
 * Says that the line changed under the hiker because an offline area holds paths it was drawn
 * without. A polite live region, so TalkBack reads it once as it appears.
 */
@Composable
private fun OfflinePathsNotice() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoticeSpacing)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.Info),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(SmallIconSize)
        )
        Text(
            text = stringResource(R.string.trail_notice_offline_paths),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_OFFLINE_PATHS)
        )
    }
}

@Composable
internal fun FollowPathsCard(
    snapsToPaths: Boolean,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(CardCornerRadius),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .toggleable(
                    value = snapsToPaths,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onToggle
                )
                .padding(CardPadding)
                .testTag(OpenHikesTestTags.TRAIL_DRAFT_SNAP),
            verticalArrangement = Arrangement.spacedBy(RowVerticalPadding)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.trail_snap_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                // The card is the switch; this one keeps the room a switch of its own would take.
                Switch(
                    checked = snapsToPaths,
                    onCheckedChange = null,
                    enabled = enabled,
                    modifier = Modifier.minimumInteractiveComponentSize()
                )
            }
            Text(
                text = stringResource(R.string.trail_snap_footer_hiking),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
