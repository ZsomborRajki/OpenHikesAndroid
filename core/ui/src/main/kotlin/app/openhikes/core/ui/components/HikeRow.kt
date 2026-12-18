package app.openhikes.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.R
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque

private val RowCornerRadius = 20.dp
private val RowMinHeight = 64.dp
private val RowPaddingHorizontal = 12.dp
private val RowPaddingVertical = 10.dp
private val RowItemGap = 12.dp
private val TouchTargetMinSize = 48.dp
private val SelectedBorderWidth = 1.5.dp
private const val SELECTED_CONTAINER_ALPHA = 0.14f

/**
 * Reusable hike list item led by the hike's own line ([HikeLineTile], read from [lines] by a leaf
 * of its own), with merged metadata semantics and optional reorder controls.
 *
 * A tap opens the hike, and the row holds nothing else beside that tap target. What else it offers
 * sits behind a long press, which plays the long-press haptic `combinedClickable` gives and opens a
 * Material menu anchored to the row: *Reorder Hikes* when [onRequestReorder] is given and the row is
 * not [isPinned], and *Delete Hike* when [onDeleteClick] is. Delete is also a custom accessibility
 * action on the row, so TalkBack and Switch Access reach it without the long press. While the list
 * [isReordering], the row offers neither, only its moves.
 */
@Suppress("LongParameterList")
@Composable
fun HikeRow(
    hike: HikeSummary,
    distanceUnit: DistanceUnit,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onDeleteClick: (() -> Unit)? = null,
    walkPhase: TrailWalkPhase? = null,
    isRecording: Boolean = false,
    isReordering: Boolean = false,
    isPinned: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onRequestReorder: (() -> Unit)? = null,
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None
) {
    val routeTint = parseHexColorOrDefault(hike.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val containerColor = if (isSelected) {
        routeTint.copy(alpha = SELECTED_CONTAINER_ALPHA)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val subtitle = remember(hike.distanceMeters, hike.dateEpochMillis, distanceUnit) {
        HikeMetricsFormatter.formatHikeSubtitle(hike.distanceMeters, hike.dateEpochMillis, distanceUnit)
    }
    val onReorderOffer = onRequestReorder?.takeUnless { isPinned }
    val hasMenu = onReorderOffer != null || onDeleteClick != null
    // Keyed on the mode, so a menu never outlives the mode it was opened in.
    var showMenu by remember(isReordering) { mutableStateOf(false) }
    val onLongClick = if (hasMenu && !isReordering) {
        { showMenu = true }
    } else {
        null
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(RowCornerRadius),
        border = if (isSelected) BorderStroke(SelectedBorderWidth, routeTint) else null,
        modifier = modifier.fillMaxWidth()
    ) {
        Box {
            HikeRowContent(
                hike = hike,
                subtitle = subtitle,
                routeTint = routeTint,
                isSelected = isSelected,
                walkPhase = walkPhase,
                isRecording = isRecording,
                isReordering = isReordering,
                isPinned = isPinned,
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                onClick = onClick,
                onLongClick = onLongClick,
                onDelete = onDeleteClick,
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
                lines = lines
            )
            // Gone outright in reorder mode, rather than fading out with Delete still in it.
            if (hasMenu && !isReordering) {
                // A menu takes one choice: its items stay live while it animates out, so a tap that
                // lands after the first choice, before the menu has left, does nothing.
                fun choose(action: () -> Unit) {
                    if (showMenu) {
                        showMenu = false
                        action()
                    }
                }
                HikeRowMenu(
                    expanded = showMenu,
                    hikeId = hike.id.value,
                    onDismiss = { showMenu = false },
                    onReorder = onReorderOffer?.let { reorder -> { choose(reorder) } },
                    onDelete = onDeleteClick?.let { delete -> { choose(delete) } }
                )
            }
        }
    }
}

/**
 * What a long press on the row offers, in a Material menu that drops from the row it was opened
 * on. [onReorder] and [onDelete] put the menu away themselves before they act. Delete comes last
 * and in the error color, as it does in hike details, and only asks: the confirmation dialog
 * behind [onDelete] is what removes the hike.
 */
@Composable
private fun HikeRowMenu(
    expanded: Boolean,
    hikeId: String,
    onDismiss: () -> Unit,
    onReorder: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onReorder != null) {
            RowReorderMenuItem(
                label = stringResource(R.string.hike_row_reorder_action),
                onClick = onReorder
            )
        }
        if (onDelete != null) {
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.hike_row_delete_action)) },
                leadingIcon = {
                    Icon(painter = painterResource(OpenHikesIcons.Delete), contentDescription = null)
                },
                onClick = onDelete,
                colors = MenuDefaults.itemColors(
                    textColor = MaterialTheme.colorScheme.error,
                    leadingIconColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.testTag(OpenHikesTestTags.hikeRowDelete(hikeId))
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun HikeRowContent(
    hike: HikeSummary,
    subtitle: String,
    routeTint: Color,
    isSelected: Boolean,
    walkPhase: TrailWalkPhase?,
    isRecording: Boolean,
    isReordering: Boolean,
    isPinned: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    lines: HikeLineLookup<HikeId>
) {
    val showsMoveButtons = isReordering && !isPinned
    Row(
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = RowMinHeight),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HikeRowSummaryButton(
            hike = hike,
            subtitle = subtitle,
            routeTint = routeTint,
            isSelected = isSelected,
            walkPhase = walkPhase,
            isRecording = isRecording,
            isReordering = isReordering,
            showsMoveButtons = showsMoveButtons,
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            onClick = onClick,
            onLongClick = onLongClick,
            onDelete = onDelete,
            onMoveUp = onMoveUp,
            onMoveDown = onMoveDown,
            lines = lines,
            modifier = Modifier.weight(1f)
        )
        if (showsMoveButtons) {
            RowMoveButtons(
                title = hike.displayTitle,
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
                moveUpTestTag = OpenHikesTestTags.hikeRowMoveUp(hike.id.value),
                moveDownTestTag = OpenHikesTestTags.hikeRowMoveDown(hike.id.value)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Suppress("LongParameterList")
@Composable
private fun HikeRowSummaryButton(
    hike: HikeSummary,
    subtitle: String,
    routeTint: Color,
    isSelected: Boolean,
    walkPhase: TrailWalkPhase?,
    isRecording: Boolean,
    isReordering: Boolean,
    showsMoveButtons: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    lines: HikeLineLookup<HikeId>,
    modifier: Modifier = Modifier
) {
    val moveUpLabel = stringResource(R.string.hike_row_move_up_description, hike.displayTitle)
    val moveDownLabel = stringResource(R.string.hike_row_move_down_description, hike.displayTitle)
    val deleteLabel = stringResource(R.string.hike_row_delete_description, hike.displayTitle)
    val interactionModifier = if (isReordering) {
        Modifier
    } else {
        Modifier.combinedClickable(
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick
        )
    }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = TouchTargetMinSize)
            .then(interactionModifier)
            .semantics(mergeDescendants = true) {
                selected = isSelected
                val actions = when {
                    showsMoveButtons -> rowMoveAccessibilityActions(
                        moveUpLabel = moveUpLabel,
                        moveDownLabel = moveDownLabel,
                        canMoveUp = canMoveUp,
                        canMoveDown = canMoveDown,
                        onMoveUp = onMoveUp,
                        onMoveDown = onMoveDown
                    )
                    !isReordering && onDelete != null -> listOf(
                        CustomAccessibilityAction(deleteLabel) {
                            onDelete()
                            true
                        }
                    )
                    else -> emptyList()
                }
                if (actions.isNotEmpty()) customActions = actions
            }
            .padding(
                start = RowPaddingHorizontal,
                // The move buttons carry their own inset; with none, the title keeps clear of the edge.
                end = if (showsMoveButtons) 0.dp else RowPaddingHorizontal,
                top = RowPaddingVertical,
                bottom = RowPaddingVertical
            )
            .testTag(OpenHikesTestTags.hikeRow(hike.id.value)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowItemGap)
    ) {
        HikeRowMark(hikeId = hike.id, routeTint = routeTint, isRecording = isRecording, lines = lines)
        HikeRowMetadata(
            title = hike.displayTitle,
            subtitle = subtitle,
            isRecording = isRecording,
            walkPhase = walkPhase,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * The leaf that reads this hike's line, so that nothing above it does: a line landing or changing
 * recomposes this tile alone, because the derived read only reports a change for this hike's own
 * line. A recording has no line until it stops, so its tile shows that it is recording.
 */
@Composable
private fun HikeRowMark(hikeId: HikeId, routeTint: Color, isRecording: Boolean, lines: HikeLineLookup<HikeId>) {
    val sketch by remember(hikeId, lines) { derivedStateOf { lines.lineOf(hikeId) } }
    HikeLineTile(
        sketch = sketch,
        tint = routeTint,
        standInIcon = if (isRecording) OpenHikesIcons.Record else OpenHikesIcons.Hiking,
        lineTestTag = OpenHikesTestTags.hikeRowLine(hikeId.value)
    )
}

@Composable
private fun HikeRowMetadata(
    title: String,
    subtitle: String,
    isRecording: Boolean,
    walkPhase: TrailWalkPhase?,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            when {
                isRecording -> ActivityBadgeChip(
                    label = stringResource(R.string.hike_row_recording),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
                walkPhase != null -> WalkPhaseChip(phase = walkPhase)
            }
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun WalkPhaseChip(phase: TrailWalkPhase) {
    val (labelRes, containerColor, contentColor) = when (phase) {
        TrailWalkPhase.FOLLOWING -> Triple(
            R.string.hike_row_walk_active,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        TrailWalkPhase.PAUSED -> Triple(
            R.string.hike_row_walk_paused,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
    ActivityBadgeChip(
        label = stringResource(labelRes),
        containerColor = containerColor,
        contentColor = contentColor
    )
}

@Composable
private fun ActivityBadgeChip(label: String, containerColor: Color, contentColor: Color) {
    Surface(
        color = containerColor,
        shape = CircleShape
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}
