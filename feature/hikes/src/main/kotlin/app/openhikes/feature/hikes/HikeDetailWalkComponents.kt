package app.openhikes.feature.hikes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.R as CoreUiR
import app.openhikes.core.ui.components.LocationOffNotice
import app.openhikes.core.ui.components.TrailCoverageRing
import app.openhikes.core.ui.components.WalkEndConfirmationDialog
import app.openhikes.core.ui.components.WalkEndRefusedDialog
import app.openhikes.core.ui.components.WalkStartRefusedDialog
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.theme.parseHexColorOrDefault
import app.openhikes.core.ui.theme.toOpaque
import kotlin.math.roundToLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

private val WalkCardCornerRadius = 24.dp
private val WalkCardPadding = 16.dp
private val WalkTouchTargetMin = 48.dp
private val WalkToggleIconSpacing = 6.dp
private val WalkRowMinHeight = 64.dp
private val PhaseDotSize = 10.dp
private val ProgressHeight = 8.dp
private const val WALK_CLOCK_TICK_MILLIS = 1_000L

/**
 * Top bar walk toggle button (`Start Hike` -> `Pause Hike` -> `Resume Hike`).
 * This is the sole pause/resume control on the hike detail screen.
 *
 * The button keeps the width of its widest label whichever one it shows, so a tap that changes the
 * label never resizes it or moves it out from under the finger: the sheet header decides from the
 * actions' width whether they sit beside the hike's name or under it, and *Pause* is narrower than
 * *Start Hike*.
 */
@Composable
internal fun WalkToggleTopBarButton(
    phase: TrailWalkPhase?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (labelRes, iconRes) = when (phase) {
        null -> R.string.walk_action_start to OpenHikesIcons.PlayArrow
        TrailWalkPhase.FOLLOWING -> R.string.walk_action_pause to OpenHikesIcons.Pause
        TrailWalkPhase.PAUSED -> R.string.walk_action_resume to OpenHikesIcons.PlayArrow
    }
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier
            .defaultMinSize(minHeight = WalkTouchTargetMin)
            .testTag(OpenHikesTestTags.WALK_TOGGLE)
    ) {
        val labels = listOf(
            stringResource(R.string.walk_action_start),
            stringResource(R.string.walk_action_pause),
            stringResource(R.string.walk_action_resume)
        )
        // The icon and label stay centered together in the room the widest label needs.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.widthIn(
                min = ButtonDefaults.IconSize + WalkToggleIconSpacing + widestLabelWidth(labels)
            )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(modifier = Modifier.width(WalkToggleIconSpacing))
                Text(
                    text = stringResource(labelRes),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** The width of the widest of [labels] in the current text style, on one line. */
@Composable
private fun widestLabelWidth(labels: List<String>): Dp {
    val textMeasurer = rememberTextMeasurer()
    val style = LocalTextStyle.current
    val density = LocalDensity.current
    return remember(labels, style, density, textMeasurer) {
        val widest = labels.maxOf { label -> textMeasurer.measure(label, style = style, maxLines = 1).size.width }
        with(density) { widest.toDp() }
    }
}

/**
 * Material 3 Expressive connected toggle group switching between Details and History tabs.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun HikeDetailSegmentRow(
    selectedTab: HikeDetailTab,
    onSelectTab: (HikeDetailTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val detailsInteraction = remember { MutableInteractionSource() }
    val historyInteraction = remember { MutableInteractionSource() }

    ButtonGroup(
        overflowIndicator = {},
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.WALK_SEGMENT),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        customItem(
            buttonGroupContent = {
                ToggleButton(
                    checked = selectedTab == HikeDetailTab.DETAILS,
                    onCheckedChange = { onSelectTab(HikeDetailTab.DETAILS) },
                    shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                    interactionSource = detailsInteraction,
                    modifier = Modifier
                        .weight(1f)
                        .animateWidth(detailsInteraction)
                        .defaultMinSize(minHeight = WalkTouchTargetMin)
                        .testTag(OpenHikesTestTags.WALK_SEGMENT_DETAILS)
                ) {
                    Text(text = stringResource(R.string.walk_tab_details), maxLines = 1)
                }
            },
            menuContent = {}
        )
        customItem(
            buttonGroupContent = {
                ToggleButton(
                    checked = selectedTab == HikeDetailTab.HISTORY,
                    onCheckedChange = { onSelectTab(HikeDetailTab.HISTORY) },
                    shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                    interactionSource = historyInteraction,
                    modifier = Modifier
                        .weight(1f)
                        .animateWidth(historyInteraction)
                        .defaultMinSize(minHeight = WalkTouchTargetMin)
                        .testTag(OpenHikesTestTags.WALK_SEGMENT_HISTORY)
                ) {
                    Text(text = stringResource(R.string.walk_tab_history), maxLines = 1)
                }
            },
            menuContent = {}
        )
    }
}

/** Start Hike stays pinned while the hiker browses below the progress card. */
@Composable
internal fun ShowRouteOverviewWhenWalkStarts(uiState: HikeDetailUiState, listState: LazyListState) {
    var wasWalking by remember(uiState.hikeId) { mutableStateOf(uiState.isWalkingThisHike) }
    LaunchedEffect(uiState.isWalkingThisHike) {
        val isBrowsingDetails = uiState.selectedTab == HikeDetailTab.DETAILS && !uiState.isRenaming
        if (uiState.isWalkingThisHike && !wasWalking && isBrowsingDetails) {
            listState.requestScrollToItem(0)
        }
        wasWalking = uiState.isWalkingThisHike
    }
}

/**
 * Live trail-following status card displayed on both the Details and History tabs while a walk
 * is active or paused on this hike. High-frequency progress and 1 Hz elapsed time are read
 * inside isolated leaf composables.
 */
@Composable
internal fun HikeActiveWalkCard(
    phase: TrailWalkPhase,
    isLocationOff: Boolean,
    tintHex: String,
    distanceUnit: DistanceUnit,
    walkProgressFlow: StateFlow<TrailWalkProgressState>,
    activeSecondsProvider: () -> Double,
    onRequestEndWalk: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(WalkCardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(WalkCardPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WalkPhaseLeafRow(
                phase = phase,
                isLocationOff = isLocationOff,
                activeSecondsProvider = activeSecondsProvider
            )
            if (isLocationOff) LocationOffNotice()
            TrailProgressLeaf(
                walkProgressFlow = walkProgressFlow,
                accentColor = accent,
                distanceUnit = distanceUnit
            )
            OutlinedButton(
                onClick = onRequestEndWalk,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = WalkTouchTargetMin)
                    .testTag(OpenHikesTestTags.WALK_CONTROLS)
            ) {
                Icon(
                    painter = painterResource(OpenHikesIcons.Stop),
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(modifier = Modifier.width(ButtonDefaults.IconSpacing))
                Text(text = stringResource(R.string.walk_action_end_and_save))
            }
        }
    }
}

@Composable
private fun WalkPhaseLeafRow(phase: TrailWalkPhase, isLocationOff: Boolean, activeSecondsProvider: () -> Double) {
    val isLive = phase == TrailWalkPhase.FOLLOWING
    var activeSeconds by remember(phase) { mutableDoubleStateOf(activeSecondsProvider()) }

    LaunchedEffect(isLive) {
        activeSeconds = activeSecondsProvider()
        while (isLive) {
            delay(WALK_CLOCK_TICK_MILLIS)
            activeSeconds = activeSecondsProvider()
        }
    }

    val dotColor = if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val phaseText = when {
        isLocationOff -> stringResource(CoreUiR.string.location_off_title)
        isLive -> stringResource(R.string.walk_phase_active)
        else -> stringResource(R.string.walk_phase_paused)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.WALK_PHASE),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(PhaseDotSize)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = phaseText,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Text(
            text = HikeMetricsFormatter.formatDuration(activeSeconds.roundToLong().toDouble()),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun TrailProgressLeaf(
    walkProgressFlow: StateFlow<TrailWalkProgressState>,
    accentColor: Color,
    distanceUnit: DistanceUnit
) {
    val progress by walkProgressFlow.collectAsStateWithLifecycle()
    val fraction = progress.coveredFraction.toFloat().coerceIn(0f, 1f)
    val percentText = HikeMetricsFormatter.formatPercent(progress.coveredFraction)
    val remainingDistance = HikeMetricsFormatter.formatDistance(progress.metersLeft, distanceUnit)
    val remainingText = stringResource(R.string.walk_progress_remaining, remainingDistance)
    val timeLeftText = progress.secondsLeft?.let {
        stringResource(R.string.walk_progress_remaining, HikeMetricsFormatter.formatWalkTimeLeft(it))
    }
    val detailLine = if (timeLeftText != null) "$remainingText · $timeLeftText" else remainingText

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.TRAIL_PROGRESS),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = percentText,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = detailLine,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            color = accentColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier = Modifier
                .fillMaxWidth()
                .height(ProgressHeight)
                .clip(CircleShape)
        )
    }
}

@Composable
internal fun WalkOtherHikeNotice(otherHikeTitle: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(WalkCardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.WALK_NOTICE)
    ) {
        Text(
            text = stringResource(R.string.walk_other_hike_notice, otherHikeTitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(WalkCardPadding)
        )
    }
}

@Composable
internal fun HikeFollowTrailCard(enabled: Boolean, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(WalkCardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = WalkRowMinHeight)
                .toggleable(value = enabled, role = Role.Switch, onValueChange = onToggle)
                .padding(horizontal = WalkCardPadding, vertical = 12.dp)
                .testTag(OpenHikesTestTags.FOLLOW_TRAIL_SWITCH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.walk_follow_trail_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.walk_follow_trail_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            // The row is the switch; this one keeps the room a switch of its own would take.
            Switch(
                checked = enabled,
                onCheckedChange = null,
                modifier = Modifier.minimumInteractiveComponentSize()
            )
        }
    }
}

@Composable
internal fun WalkHistoryEmptyCard(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(WalkCardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(OpenHikesTestTags.WALK_HISTORY_EMPTY)
    ) {
        Column(
            modifier = Modifier.padding(WalkCardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.History),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.walk_history_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.walk_history_empty_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun WalkHistoryRow(walk: HikeWalk, tintHex: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val accent = parseHexColorOrDefault(tintHex, MaterialTheme.colorScheme.primary).toOpaque()
    val subtitle = stringResource(
        R.string.walk_row_hiked_subtitle,
        HikeMetricsFormatter.formatPercent(walk.coveredFraction),
        HikeMetricsFormatter.formatDuration(walk.activeSeconds),
        walkEndReasonLabel(walk.endReason)
    )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(WalkCardCornerRadius),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = WalkRowMinHeight)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = WalkCardPadding, vertical = 12.dp)
                .testTag(OpenHikesTestTags.walkRow(walk.id)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            TrailCoverageRing(fraction = walk.coveredFraction, tint = accent)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = HikeMetricsFormatter.formatDate(walk.startedAtEpochMillis),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                painter = painterResource(OpenHikesIcons.ChevronRight),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun EndWalkConfirmationDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    WalkEndConfirmationDialog(onConfirm = onConfirm, onDismiss = onDismiss)
}

@Composable
internal fun EndWalkRefusedDialog(onDismiss: () -> Unit) {
    WalkEndRefusedDialog(onDismiss = onDismiss)
}

@Composable
internal fun StartWalkRefusedDialog(onDismiss: () -> Unit) {
    WalkStartRefusedDialog(onDismiss = onDismiss)
}

@Composable
private fun walkEndReasonLabel(reason: TrailWalkEndReason): String = when (reason) {
    TrailWalkEndReason.REACHED_END -> stringResource(R.string.walk_reason_reached_end)
    TrailWalkEndReason.ABANDONED -> stringResource(R.string.walk_reason_abandoned)
    TrailWalkEndReason.RECORDED -> stringResource(R.string.walk_reason_recorded)
    TrailWalkEndReason.ROUTE_CHANGED -> stringResource(R.string.walk_reason_route_changed)
    TrailWalkEndReason.ENDED -> stringResource(R.string.walk_reason_ended)
}
