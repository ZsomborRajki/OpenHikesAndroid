package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.HikeRecordingTilePresentation
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStartHandoff
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.model.SharedRecordingSnapshot
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Single authority coordinating Quick Settings tile reads and start/stop actions, and the Start a
 * launcher shortcut or an Assistant link asks for, against [RecordingController] and
 * [TrailWalkController].
 *
 * Mirrors iOS `HikeIntentCoordinator.toggleHikeRecording` with Android 16+ foreground-service
 * eligibility safety:
 * - Settles crash recovery before checking phase on cold tile launches.
 * - Never starts a `location` foreground service from the Quick Settings shade in the background;
 *   always hands off to the foreground Activity (after checking for an active trail walk conflict).
 * - Never silently ends an active trail walk or discards keepsakes (photos/places) from the shade.
 * - Re-verifies emptiness under the recording engine lock before silently discarding a short session.
 * - Hands a failed final save to the recording screen, which owns Retry Save and Discard, instead
 *   of reporting the kept recording as a paused hike that the next tap fails to stop again.
 */
@Singleton
class QuickSettingsRecordingCoordinator @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val launchConfigHolder: LaunchConfigHolder,
    private val snapshotStore: WidgetSnapshotStore,
    private val updateDispatcher: WidgetUpdateDispatcher
) {

    /**
     * What the tile shows, and for which recording: the live session once this process knows it,
     * or else the stored snapshot an earlier process left.
     */
    fun currentPresentation(storedSnapshot: SharedRecordingSnapshot?): HikeRecordingTilePresentation {
        val state = recordingController.state.value
        return if (state.phase != RecordingPhase.IDLE || state.sessionId != null || state.recoverySettled) {
            HikeRecordingTilePresentation(
                controlState = HikeRecordingControlState.fromPhase(
                    phase = state.phase,
                    hasSession = state.sessionId != null,
                    canRetrySave = state.canRetrySave
                ),
                sessionId = state.sessionId
            )
        } else {
            HikeRecordingTilePresentation(
                controlState = HikeRecordingControlState.fromSnapshot(storedSnapshot),
                sessionId = storedSnapshot?.sessionId
            )
        }
    }

    /**
     * A tap presented as Stop ends only the recording it was drawn for ([presentedSessionId], or
     * else the stored snapshot it was drawn from): a recording that started while recovery was
     * settling is answered [QuickSettingsToggleOutcome.RecordingChanged], never stopped.
     */
    suspend fun toggleRecording(
        presentedControlState: HikeRecordingControlState? = null,
        presentedSessionId: String? = null
    ): QuickSettingsToggleOutcome {
        val storedBeforeRecovery = loadUnsettledStoredSnapshot()
        val storedPresentsStop = storedBeforeRecovery != null &&
            HikeRecordingControlState.fromSnapshot(storedBeforeRecovery).offersStop
        val tapPresentedAsStop = presentedControlState?.offersStop == true || storedPresentsStop
        val stopTarget = when {
            !tapPresentedAsStop -> null
            presentedControlState?.offersStop == true && presentedSessionId != null -> presentedSessionId
            else -> storedBeforeRecovery?.sessionId ?: presentedSessionId
        }

        settleColdRecoveryIfNeeded()
        // Retry Save only opens the failed session the tile showed, even after an unlock.
        if (presentedControlState == HikeRecordingControlState.SAVE_FAILED) {
            return if (presentedSessionId != null && needsSaveRetry(presentedSessionId)) {
                QuickSettingsToggleOutcome.NeedsSaveRetry
            } else {
                QuickSettingsToggleOutcome.RecordingChanged
            }
        }
        return toggleStartOrStop(presentedControlState, tapPresentedAsStop, stopTarget)
    }

    private suspend fun toggleStartOrStop(
        presentedControlState: HikeRecordingControlState?,
        tapPresentedAsStop: Boolean,
        stopTarget: String?
    ): QuickSettingsToggleOutcome {
        val state = recordingController.state.value
        // A Start drawn before unlock or recovery cannot authorize stopping a newly live session.
        if (presentedControlState == HikeRecordingControlState.IDLE && state.sessionId != null) {
            return QuickSettingsToggleOutcome.RecordingChanged
        }
        return when (state.phase) {
            RecordingPhase.IDLE -> handleInactiveToggle(tapPresentedAsStop, stopTarget, state)
            RecordingPhase.FAILED -> handleFailedToggle(tapPresentedAsStop, stopTarget, state)
            RecordingPhase.WAITING_FOR_FIX,
            RecordingPhase.RECORDING,
            RecordingPhase.PAUSED -> stopActiveRecording(expectedSessionId = stopTarget)
            RecordingPhase.SAVING,
            RecordingPhase.RECOVERING -> QuickSettingsToggleOutcome.BusyFinishing
        }
    }

    private suspend fun loadUnsettledStoredSnapshot(): SharedRecordingSnapshot? {
        val state = recordingController.state.value
        return if (state.phase == RecordingPhase.IDLE && state.sessionId == null && !state.recoverySettled) {
            snapshotStore.loadRecording()
        } else {
            null
        }
    }

    private suspend fun handleInactiveToggle(
        tapPresentedAsStop: Boolean,
        presentedSessionId: String?,
        state: RecordingSessionState
    ): QuickSettingsToggleOutcome = if (tapPresentedAsStop) {
        reconcileStaleStopTap(presentedSessionId, state)
    } else {
        startFromTile()
    }

    private suspend fun handleFailedToggle(
        tapPresentedAsStop: Boolean,
        presentedSessionId: String?,
        state: RecordingSessionState
    ): QuickSettingsToggleOutcome {
        val sessionId = state.sessionId
        return when {
            sessionId != null && presentedSessionId != null && sessionId != presentedSessionId ->
                QuickSettingsToggleOutcome.RecordingChanged
            sessionId != null && state.failure is RecordingFailure.Discard -> {
                // The hiker already discarded this recording; finish that, never save it.
                if (recordingController.discardSession(sessionId)) {
                    QuickSettingsToggleOutcome.StoppedEmpty
                } else {
                    QuickSettingsToggleOutcome.NeedsDiscardRetry
                }
            }
            sessionId != null && !state.canRetrySave -> {
                recordingController.dismissFailure()
                stopActiveRecording(expectedSessionId = sessionId)
            }
            sessionId == null -> handleInactiveToggle(tapPresentedAsStop, presentedSessionId, state)
            else -> QuickSettingsToggleOutcome.NeedsSaveRetry
        }
    }

    private suspend fun reconcileStaleStopTap(
        presentedSessionId: String?,
        state: RecordingSessionState
    ): QuickSettingsToggleOutcome {
        val candidateId = presentedSessionId ?: snapshotStore.loadRecording()?.sessionId
        val live = recordingController.state.value
        val inactiveNow = live.sessionId == null &&
            (live.phase == RecordingPhase.IDLE || live.phase == RecordingPhase.FAILED)
        if (candidateId != null && inactiveNow && snapshotStore.clearRecording(candidateId)) {
            updateDispatcher.requestTrailWidgetUpdate()
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
        return if (state.keptRecording != null) {
            QuickSettingsToggleOutcome.StoppedKept
        } else {
            QuickSettingsToggleOutcome.AlreadyStopped
        }
    }

    /**
     * What a Start asked for outside the recording screen comes to once MainActivity is in the
     * foreground. Crash recovery is settled first, as an ordinary launch settles it, so an
     * interrupted recording is restored and shown rather than started over.
     *
     * Only a trusted caller (the tile's hand-off, a launcher shortcut) acts on
     * [RecordingStartHandoff.START] by starting; an exported link only opens the recording screen.
     */
    suspend fun foregroundStartHandoff(): RecordingStartHandoff {
        val state = settledRecording(automaticallyResume = true)
        return when {
            // A stopped recording kept for a launch that can save it holds the journal a new one
            // would replace: the recording screen says so.
            state.isActive || state.keptRecording != null -> RecordingStartHandoff.SHOW_RECORDING
            trailWalkController.sessionState.value.isWalkActive -> RecordingStartHandoff.CONFIRM_WALK_END
            else -> RecordingStartHandoff.START
        }
    }

    /** The recording, once whatever an earlier process left open is restored, a followed trail included. */
    internal suspend fun settledRecording(automaticallyResume: Boolean): RecordingSessionState {
        settleColdRecoveryIfNeeded(automaticallyResume)
        // The shell can already be opening the journal. Only its settled state decides anything.
        return recordingController.state.first { it.phase != RecordingPhase.RECOVERING }
    }

    private suspend fun settleColdRecoveryIfNeeded(automaticallyResume: Boolean = false) {
        val current = recordingController.state.value
        val canRecover = !launchConfigHolder.current.value.disableAutomaticRecovery &&
            current.phase == RecordingPhase.IDLE &&
            current.sessionId == null
        if (canRecover) {
            recordingController.recoverOpenSession(automaticallyResume = automaticallyResume)
        }
        // A cold launch restores a saved walk on another coroutine; until it has, a walk under way
        // reads as none, and a Start would begin a recording beside it.
        trailWalkController.restoreAtLaunch()
    }

    private fun startFromTile(): QuickSettingsToggleOutcome {
        val walk = trailWalkController.sessionState.value
        return if (walk.isWalkActive) {
            QuickSettingsToggleOutcome.NeedsWalkEndConfirmation
        } else {
            // Android's while-in-use location FGS restrictions forbid starting RecordingForegroundService
            // while the app has no visible foreground Activity even when fine location is granted.
            QuickSettingsToggleOutcome.NeedsForegroundStart
        }
    }

    /**
     * Ends the recording from a surface outside the app's screens (this tile, or a paired watch)
     * under the same rules: a walked leg saves under its suggested title, an empty session ends
     * cleanly, and a short session holding keepsakes is never discarded here. Given
     * [expectedSessionId], it ends only that recording.
     */
    suspend fun stopActiveRecording(expectedSessionId: String? = null): QuickSettingsToggleOutcome {
        val decision = recordingController.settledStopDecision()
        return when {
            decision == null -> QuickSettingsToggleOutcome.BusyFinishing
            expectedSessionId != null && decision.sessionId != expectedSessionId ->
                QuickSettingsToggleOutcome.RecordingChanged
            else -> stop(decision)
        }
    }

    private suspend fun stop(decision: SettledRecordingStop): QuickSettingsToggleOutcome = when (decision.step) {
        RecordingStopStep.ASK_NAME -> saveSessionFromTile(decision.sessionId)
        RecordingStopStep.END_EMPTY -> when (
            val result = recordingController.discardSessionIfEmpty(
                decision.sessionId
            )
        ) {
            EmptySessionDiscardResult.Discarded -> QuickSettingsToggleOutcome.StoppedEmpty
            EmptySessionDiscardResult.StaleOrBusy -> QuickSettingsToggleOutcome.BusyFinishing
            EmptySessionDiscardResult.CleanupFailed -> QuickSettingsToggleOutcome.NeedsDiscardRetry
            is EmptySessionDiscardResult.NotEmpty -> when (result.currentStep) {
                RecordingStopStep.ASK_NAME -> saveSessionFromTile(decision.sessionId)
                RecordingStopStep.CONFIRM_DISCARD ->
                    QuickSettingsToggleOutcome.NeedsDiscardConfirmation(decision.sessionId)
                RecordingStopStep.END_EMPTY -> QuickSettingsToggleOutcome.BusyFinishing
            }
        }
        RecordingStopStep.CONFIRM_DISCARD -> QuickSettingsToggleOutcome.NeedsDiscardConfirmation(decision.sessionId)
    }

    /**
     * The tile and the watch show the hiker no name, so none is offered: the save takes the best it
     * has by then, the start's town and a trail the save matches included, rather than whatever the
     * live walk said a moment before.
     */
    private suspend fun saveSessionFromTile(sessionId: String): QuickSettingsToggleOutcome = recordingController.stop(
        customName = null,
        offeredTitle = null,
        expectedSessionId = sessionId
    ).fold(
        onSuccess = { hike -> QuickSettingsToggleOutcome.StoppedSaved(hike.id) },
        onFailure = { error ->
            when {
                error is RecordingKeptException -> QuickSettingsToggleOutcome.StoppedKept
                needsSaveRetry(sessionId) -> QuickSettingsToggleOutcome.NeedsSaveRetry
                else -> QuickSettingsToggleOutcome.Failed(error.message ?: "Unable to save hike")
            }
        }
    )

    private fun needsSaveRetry(sessionId: String): Boolean {
        val state = recordingController.state.value
        return state.phase == RecordingPhase.FAILED && state.canRetrySave && state.sessionId == sessionId
    }
}
