package app.openhikes.feature.recording

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.RecordingEnergyReason
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.ui.components.SheetContextActions
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderFilledActionEndPadding
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.components.TrailPlaceRowContent
import app.openhikes.core.ui.components.trailDifficultyPresentation
import app.openhikes.core.ui.components.trailSurfacePresentation
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.flow.StateFlow

private val TouchTargetMin = 48.dp
private val NoticeCornerRadius = 18.dp
private val IconSize = 18.dp
private const val STALE_TRAIL_ALPHA = 0.6f

/**
 * Pinned header of the recording sheet: the live phase under the title, the point count, and the
 * recording's map actions on a chip row beneath.
 *
 * Leaves with a Back arrow, not Close: the recording carries on after the sheet is left, and a
 * Close button here would read as ending it.
 */
@Composable
internal fun RecordingHeaderBar(
    session: RecordingSessionState,
    statsFlow: StateFlow<RecordingStatsSnapshot>,
    sheetActions: SheetContextActions,
    onBack: () -> Unit
) {
    SheetHeader(
        title = stringResource(R.string.recording_screen_title),
        navigation = SheetHeaderNavigation.BACK,
        onNavigate = onBack,
        navigationTestTag = OpenHikesTestTags.RECORDING_BACK,
        contextActions = sheetActions,
        subtitle = {
            Text(
                text = phaseLabel(session.phase, session.isAutoPaused),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(OpenHikesTestTags.RECORDING_PHASE)
            )
        }
    ) {
        RecordingPointBadge(
            statsFlow = statsFlow,
            modifier = Modifier.padding(end = SheetHeaderFilledActionEndPadding)
        )
    }
}

@Composable
private fun RecordingPointBadge(statsFlow: StateFlow<RecordingStatsSnapshot>, modifier: Modifier = Modifier) {
    val stats by statsFlow.collectAsStateWithLifecycle()
    val count = stats.pointCount
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
    ) {
        Text(
            text = pluralStringResource(R.plurals.recording_points_badge, count, count),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag(OpenHikesTestTags.RECORDING_POINT_COUNT)
        )
    }
}

@Composable
internal fun RecordingTrailLine(phase: RecordingPhase, statsFlow: StateFlow<RecordingStatsSnapshot>) {
    if (phase == RecordingPhase.IDLE) return
    val stats by statsFlow.collectAsStateWithLifecycle()
    val trail = stats.currentTrail?.takeUnless { it.isEmpty }
    val dominant = stats.dominantTrailName?.takeIf { it.isNotBlank() }
    if (trail != null) {
        val primary = trail.name ?: stringResource(R.string.recording_on_mapped_trail)
        val descriptors = buildList {
            if (trail.difficulty.isSurveyed) add(trailDifficultyPresentation(trail.difficulty).displayName)
            if (trail.surface.isSurveyed) add(trailSurfacePresentation(trail.surface).displayName)
        }
        val visibleText = (listOf(primary) + descriptors).joinToString(" · ")
        val spokenLead = if (trail.name != null) {
            stringResource(R.string.recording_current_trail_spoken_named, primary)
        } else {
            primary
        }
        val spoken = if (descriptors.isNotEmpty()) {
            stringResource(
                R.string.recording_current_trail_spoken_with_details,
                spokenLead,
                descriptors.joinToString(", ")
            )
        } else {
            spokenLead
        }
        RecordingTrailBanner(
            text = visibleText,
            spokenLabel = spoken,
            alpha = if (stats.isCurrentTrailStale) STALE_TRAIL_ALPHA else 1f
        )
    } else if (dominant != null) {
        val label = stringResource(R.string.recording_followed_trail, dominant)
        RecordingTrailBanner(
            text = label,
            spokenLabel = label,
            alpha = 1f
        )
    }
}

@Composable
private fun RecordingTrailBanner(text: String, spokenLabel: String, alpha: Float) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .alpha(alpha)
            .testTag(OpenHikesTestTags.RECORDING_CURRENT_TRAIL)
            .clearAndSetSemantics { contentDescription = spokenLabel }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Route),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(IconSize)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
internal fun RecordingRecoveryNotice(
    recoveryState: RecordingRecoveryState,
    distanceUnit: DistanceUnit,
    onDismiss: () -> Unit
) {
    when (recoveryState) {
        RecordingRecoveryState.Absent -> Unit
        RecordingRecoveryState.Resumed -> ResumedRecoveryCard(onDismiss = onDismiss)
        is RecordingRecoveryState.NeedsDecision -> NeedsDecisionRecoveryCard(
            summary = recoveryState.summary,
            distanceUnit = distanceUnit
        )
    }
}

@Composable
private fun ResumedRecoveryCard(onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_RECOVERY_NOTICE)
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.recording_recovery_resumed_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Text(
                    text = stringResource(R.string.recording_recovery_resumed_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(OpenHikesTestTags.RECORDING_RECOVERY_DISMISS)
            ) {
                Text(stringResource(R.string.recording_action_dismiss))
            }
        }
    }
}

@Composable
private fun NeedsDecisionRecoveryCard(
    summary: app.openhikes.core.model.RecordingRecoverySummary,
    distanceUnit: DistanceUnit
) {
    val distance = HikeMetricsFormatter.formatDistance(summary.distanceMeters, distanceUnit)
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_RECOVERY_NOTICE)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.recording_recovery_decision_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = pluralStringResource(
                    R.plurals.recording_recovery_decision_body,
                    summary.pointCount,
                    distance,
                    summary.pointCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
        }
    }
}

@Composable
internal fun RecordingConditionsNotice(session: RecordingSessionState) {
    val message = when {
        session.isAutoPaused -> stringResource(R.string.recording_notice_auto_paused)
        session.energyProfile.reason == RecordingEnergyReason.LOW_POWER_AND_HOT ->
            stringResource(R.string.recording_notice_low_power_and_hot)
        session.energyProfile.reason == RecordingEnergyReason.LOW_POWER ->
            stringResource(R.string.recording_notice_low_power)
        session.energyProfile.reason == RecordingEnergyReason.THERMAL ->
            stringResource(R.string.recording_notice_thermal)
        session.energyProfile.reason == RecordingEnergyReason.STATIONARY ->
            stringResource(R.string.recording_notice_stationary)
        else -> null
    } ?: return

    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_CONDITIONS_NOTICE)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(14.dp)
        )
    }
}

@Composable
internal fun RecordingFailureBanner(
    failure: RecordingFailure,
    canRetrySave: Boolean,
    onAction: (RecordingAction) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(NoticeCornerRadius),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.RECORDING_FAILURE_DIALOG)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Warning),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(IconSize)
                )
                Text(
                    text = failureMessage(failure),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canRetrySave) {
                    Button(
                        onClick = { onAction(RecordingAction.RetrySave) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = TouchTargetMin)
                            .testTag(OpenHikesTestTags.RECORDING_RETRY_SAVE)
                    ) {
                        Text(stringResource(R.string.recording_action_retry_save))
                    }
                    OutlinedButton(
                        onClick = { onAction(RecordingAction.RequestDiscard) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = TouchTargetMin)
                            .testTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON)
                    ) {
                        Text(stringResource(R.string.recording_action_discard))
                    }
                } else {
                    // A library this launch could not open stays closed until the next one.
                    if (failure != RecordingFailure.LibraryUnavailable) {
                        Button(
                            onClick = { onAction(RecordingAction.TryAgain) },
                            modifier = Modifier
                                .defaultMinSize(minHeight = TouchTargetMin)
                                .testTag(OpenHikesTestTags.RECORDING_TRY_AGAIN_BUTTON)
                        ) {
                            Text(stringResource(R.string.recording_action_try_again))
                        }
                    }
                    TextButton(
                        onClick = { onAction(RecordingAction.DismissFailure) },
                        modifier = Modifier.defaultMinSize(minHeight = TouchTargetMin)
                    ) {
                        Text(stringResource(R.string.recording_action_dismiss))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RecordingControlsBar(session: RecordingSessionState, onAction: (RecordingAction) -> Unit) {
    when (session.phase) {
        RecordingPhase.IDLE -> Button(
            onClick = { onAction(RecordingAction.Start) },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TouchTargetMin)
                .testTag(OpenHikesTestTags.RECORDING_START_BUTTON)
        ) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Record),
                contentDescription = null,
                modifier = Modifier.size(IconSize)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.recording_action_start))
        }
        RecordingPhase.WAITING_FOR_FIX,
        RecordingPhase.RECORDING -> RecordingActiveControlsRow(onAction = onAction)
        RecordingPhase.PAUSED -> RecordingPausedControlsColumn(onAction = onAction)
        RecordingPhase.SAVING,
        RecordingPhase.RECOVERING -> LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
        RecordingPhase.FAILED -> Unit
    }
}

@Composable
private fun RecordingActiveControlsRow(onAction: (RecordingAction) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FilledTonalButton(
            onClick = { onAction(RecordingAction.Pause) },
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = TouchTargetMin)
                .testTag(OpenHikesTestTags.RECORDING_PAUSE_BUTTON)
        ) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Pause),
                contentDescription = null,
                modifier = Modifier.size(IconSize)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.recording_action_pause))
        }
        Button(
            onClick = { onAction(RecordingAction.Stop) },
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError
            ),
            modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = TouchTargetMin)
                .testTag(OpenHikesTestTags.RECORDING_STOP_BUTTON)
        ) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Stop),
                contentDescription = null,
                modifier = Modifier.size(IconSize)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.recording_action_stop))
        }
    }
}

@Composable
private fun RecordingPausedControlsColumn(onAction: (RecordingAction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = { onAction(RecordingAction.Resume) },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_RESUME_BUTTON)
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.PlayArrow),
                    contentDescription = null,
                    modifier = Modifier.size(IconSize)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.recording_action_resume))
            }
            FilledTonalButton(
                onClick = { onAction(RecordingAction.Stop) },
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = TouchTargetMin)
                    .testTag(OpenHikesTestTags.RECORDING_STOP_BUTTON)
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.Stop),
                    contentDescription = null,
                    modifier = Modifier.size(IconSize)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.recording_action_stop))
            }
        }
        OutlinedButton(
            onClick = { onAction(RecordingAction.RequestDiscard) },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = TouchTargetMin)
                .testTag(OpenHikesTestTags.RECORDING_DISCARD_BUTTON)
        ) {
            Text(stringResource(R.string.recording_action_discard))
        }
    }
}

@Composable
private fun phaseLabel(phase: RecordingPhase, isAutoPaused: Boolean): String = when (phase) {
    RecordingPhase.IDLE -> stringResource(R.string.recording_phase_idle)
    RecordingPhase.RECOVERING -> stringResource(R.string.recording_phase_recovering)
    RecordingPhase.WAITING_FOR_FIX -> stringResource(R.string.recording_phase_waiting_for_fix)
    RecordingPhase.RECORDING -> stringResource(R.string.recording_phase_recording)
    RecordingPhase.PAUSED -> if (isAutoPaused) {
        stringResource(R.string.recording_phase_auto_paused)
    } else {
        stringResource(R.string.recording_phase_paused)
    }
    RecordingPhase.SAVING -> stringResource(R.string.recording_phase_saving)
    RecordingPhase.FAILED -> stringResource(R.string.recording_phase_failed)
}

@Composable
private fun failureMessage(failure: RecordingFailure): String = when (failure) {
    RecordingFailure.LocationDenied -> stringResource(R.string.recording_failure_location_denied)
    RecordingFailure.PreciseLocationRequired -> stringResource(R.string.recording_failure_precise_required)
    RecordingFailure.TooShort -> stringResource(R.string.recording_failure_too_short)
    RecordingFailure.StorageUnavailable -> stringResource(R.string.recording_failure_storage_unavailable)
    RecordingFailure.LibraryUnavailable -> stringResource(R.string.recording_failure_library_unavailable)
    is RecordingFailure.Storage -> stringResource(R.string.recording_failure_storage)
    is RecordingFailure.Save -> stringResource(R.string.recording_failure_save_generic)
    is RecordingFailure.Discard -> stringResource(R.string.recording_failure_discard)
}

@Composable
internal fun RecordingPlacesSection(
    places: List<TrailPoint>,
    distanceUnit: DistanceUnit,
    onOpenPlace: (String) -> Unit
) {
    if (places.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.recording_places_section_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(NoticeCornerRadius),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(OpenHikesTestTags.HIKE_PLACES)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                places.forEachIndexed { index, place ->
                    if (index > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = TouchTargetMin)
                            .clickable(role = Role.Button) { onOpenPlace(place.id) }
                            .semantics(mergeDescendants = true) {}
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag(OpenHikesTestTags.TRAIL_PLACE_ROW)
                    ) {
                        TrailPlaceRowContent(
                            row = TrailPlaceRow(place = place, anchor = null),
                            distanceUnit = distanceUnit,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            painter = androidx.compose.ui.res.painterResource(OpenHikesIcons.ChevronRight),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
