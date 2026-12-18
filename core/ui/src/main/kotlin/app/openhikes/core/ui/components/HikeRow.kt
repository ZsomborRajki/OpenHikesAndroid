package app.openhikes.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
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

/** Lines an outing's figures may take beside its ring, where one line cuts the time off. */
private const val OUTING_SUBTITLE_MAX_LINES = 2

/**
 * One time a hike was hiked, which a [HikeRow] shows in place of the hike's own length and date.
 *
 * The library's History lists a trail once for every walk along it, so such a row is named by the
 * outing ([key], unique in the list, where a hike's id is not) and says the outing's own figures:
 * [subtitle] as drawn, on up to two lines, and [spokenSubtitle] for TalkBack. A walk along a saved
 * trail ends with the ring of how much of the trail it covered ([coveredFraction], with
 * [coveredLabel] in its middle); a recording or a timed file has none.
 */
@Immutable
data class HikeRowOuting(
    val key: String,
    val subtitle: String,
    val spokenSubtitle: String,
    val coveredFraction: Double? = null,
    val coveredLabel: String? = null
)

/**
 * Reusable hike list item led by the hike's own line ([HikeLineTile], read from [lines] by a leaf
 * of its own), with merged metadata semantics and optional reorder controls.
 *
 * Given an [outing], the row is that one time the hike was hiked instead ([HikeRowOuting]): its
 * figures and ring, under tags named by the outing, in a list such as the library's History.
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
    lines: HikeLineLookup<HikeId> = HikeLineLookup.None,
    outing: HikeRowOuting? = null
) {
    val routeTint = parseHexColorOrDefault(hike.tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val containerColor = if (isSelected) {
        routeTint.copy(alpha = SELECTED_CONTAINER_ALPHA)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val subtitle = outing?.subtitle ?: remember(hike.distanceMeters, hike.dateEpochMillis, distanceUnit) {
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
                lines = lines,
                outing = outing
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
    lines: HikeLineLookup<HikeId>,
    outing: HikeRowOuting?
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
            outing = outing,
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
    outing: HikeRowOuting?,
    modifier: Modifier = Modifier
) {
    val moveUpLabel = stringResource(R.string.hike_row_move_up_description, hike.displayTitle)
    val moveDownLabel = stringResource(R.string.hike_row_move_down_description, hike.displayTitle)
    val deleteLabel = stringResource(R.string.hike_row_delete_description, hike.displayTitle)
    val rowTestTag = outing?.let { OpenHikesTestTags.libraryHistoryRow(it.key) }
        ?: OpenHikesTestTags.hikeRow(hike.id.value)
    val interactionModifier = if (isReordering) {
        Modifier
    } else {
        Modifier.combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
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
            .testTag(rowTestTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RowItemGap)
    ) {
        HikeRowSummary(
            hike = hike,
            subtitle = subtitle,
            routeTint = routeTint,
            walkPhase = walkPhase,
            isRecording = isRecording,
            lines = lines,
            outing = outing
        )
    }
}

/** What the row says: the hike's line, its title and figures, and an outing's ring. */
@Suppress("LongParameterList")
@Composable
private fun RowScope.HikeRowSummary(
    hike: HikeSummary,
    subtitle: String,
    routeTint: Color,
    walkPhase: TrailWalkPhase?,
    isRecording: Boolean,
    lines: HikeLineLookup<HikeId>,
    outing: HikeRowOuting?
) {
    HikeRowMark(
        hikeId = hike.id,
        routeTint = routeTint,
        isRecording = isRecording,
        lines = lines,
        lineTestTag = outing?.let { OpenHikesTestTags.libraryHistoryRowLine(it.key) }
            ?: OpenHikesTestTags.hikeRowLine(hike.id.value)
    )
    HikeRowMetadata(
        title = hike.displayTitle,
        subtitle = subtitle,
        spokenSubtitle = outing?.spokenSubtitle,
        subtitleMaxLines = if (outing != null) OUTING_SUBTITLE_MAX_LINES else 1,
        isRecording = isRecording,
        walkPhase = walkPhase,
        modifier = Modifier.weight(1f)
    )
    outing?.coveredFraction?.let { fraction ->
        TrailCoverageRing(fraction = fraction, tint = routeTint, label = outing.coveredLabel)
    }
}

/**
 * The leaf that reads this hike's line, so that nothing above it does: a line landing or changing
 * recomposes this tile alone, because the derived read only reports a change for this hike's own
 * line. A recording has no line until it stops, so its tile shows that it is recording.
 */
@Composable
private fun HikeRowMark(
    hikeId: HikeId,
    routeTint: Color,
    isRecording: Boolean,
    lines: HikeLineLookup<HikeId>,
    lineTestTag: String
) {
    val sketch by remember(hikeId, lines) { derivedStateOf { lines.lineOf(hikeId) } }
    HikeLineTile(
        sketch = sketch,
        tint = routeTint,
        standInIcon = if (isRecording) OpenHikesIcons.Record else OpenHikesIcons.Hiking,
        lineTestTag = lineTestTag
    )
}

@Suppress("LongParameterList")
@Composable
private fun HikeRowMetadata(
    title: String,
    subtitle: String,
    spokenSubtitle: String?,
    subtitleMaxLines: Int,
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
            maxLines = subtitleMaxLines,
            overflow = TextOverflow.Ellipsis,
            // The figures in words for TalkBack, read after the title as the drawn line would be.
            modifier = if (spokenSubtitle != null) {
                Modifier.clearAndSetSemantics { text = AnnotatedString(spokenSubtitle) }
            } else {
                Modifier
            }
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
