package app.openhikes.core.location

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.HikeRecordingControlState
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.SharedRecordingSnapshot
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single authority coordinating Quick Settings tile reads and start/stop actions against
 * [RecordingController] and [TrailWalkController].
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
    private val launchConfigHolder: LaunchConfigHolder
) {
    fun currentControlState(storedSnapshot: SharedRecordingSnapshot?): HikeRecordingControlState {
        val state = recordingController.state.value
        return if (state.phase != RecordingPhase.IDLE || state.sessionId != null) {
            HikeRecordingControlState.fromPhase(
                phase = state.phase,
                hasSession = state.sessionId != null,
                canRetrySave = state.canRetrySave
            )
        } else {
            HikeRecordingControlState.fromSnapshot(storedSnapshot)
        }
    }

    suspend fun toggleRecording(): QuickSettingsToggleOutcome {
        settleColdRecoveryIfNeeded()
        val state = recordingController.state.value
        return when (state.phase) {
            RecordingPhase.IDLE -> startFromTile()
            RecordingPhase.FAILED -> {
                val sessionId = state.sessionId
                if (sessionId != null && state.failure is RecordingFailure.Discard) {
                    // The hiker already discarded this recording; finish that, never save it.
                    if (recordingController.discardSession(sessionId)) {
                        QuickSettingsToggleOutcome.StoppedEmpty
                    } else {
                        QuickSettingsToggleOutcome.Failed("Unable to discard recording")
                    }
                } else if (state.sessionId != null && !state.canRetrySave) {
                    recordingController.dismissFailure()
                    stopFromTile()
                } else if (state.sessionId == null) {
                    startFromTile()
                } else {
                    QuickSettingsToggleOutcome.NeedsSaveRetry
                }
            }
            RecordingPhase.WAITING_FOR_FIX,
            RecordingPhase.RECORDING,
            RecordingPhase.PAUSED -> stopFromTile()
            RecordingPhase.SAVING,
            RecordingPhase.RECOVERING -> QuickSettingsToggleOutcome.BusyFinishing
        }
    }

    private suspend fun settleColdRecoveryIfNeeded() {
        val current = recordingController.state.value
        val canRecover = !launchConfigHolder.current.value.disableAutomaticRecovery &&
            current.phase == RecordingPhase.IDLE &&
            current.sessionId == null
        if (canRecover) {
            recordingController.recoverOpenSession(automaticallyResume = false)
        }
    }

    private fun startFromTile(): QuickSettingsToggleOutcome {
        val walk = trailWalkController.sessionState.value
        return if (walk.isWalkActive) {
            QuickSettingsToggleOutcome.NeedsWalkEndConfirmation(
                walkTitle = walk.walkedHikeTitle.ifBlank { DEFAULT_WALK_TITLE }
            )
        } else {
            // Android's while-in-use location FGS restrictions forbid starting RecordingForegroundService
            // while the app has no visible foreground Activity even when fine location is granted.
            QuickSettingsToggleOutcome.NeedsForegroundStart
        }
    }

    private suspend fun stopFromTile(): QuickSettingsToggleOutcome {
        val decision = recordingController.settledStopDecision()
            ?: return QuickSettingsToggleOutcome.BusyFinishing
        return when (decision.step) {
            RecordingStopStep.ASK_NAME -> saveSessionFromTile(decision.sessionId)
            RecordingStopStep.END_EMPTY -> when (
                val result = recordingController.discardSessionIfEmpty(
                    decision.sessionId
                )
            ) {
                EmptySessionDiscardResult.Discarded -> QuickSettingsToggleOutcome.StoppedEmpty
                EmptySessionDiscardResult.StaleOrBusy -> QuickSettingsToggleOutcome.BusyFinishing
                EmptySessionDiscardResult.CleanupFailed -> QuickSettingsToggleOutcome.Failed(
                    "Unable to discard recording"
                )
                is EmptySessionDiscardResult.NotEmpty -> when (result.currentStep) {
                    RecordingStopStep.ASK_NAME -> saveSessionFromTile(decision.sessionId)
                    RecordingStopStep.CONFIRM_DISCARD -> QuickSettingsToggleOutcome.NeedsDiscardConfirmation
                    RecordingStopStep.END_EMPTY -> QuickSettingsToggleOutcome.BusyFinishing
                }
            }
            RecordingStopStep.CONFIRM_DISCARD -> QuickSettingsToggleOutcome.NeedsDiscardConfirmation
        }
    }

    private suspend fun saveSessionFromTile(sessionId: String): QuickSettingsToggleOutcome {
        val offered = recordingController.suggestedTitleForSession(sessionId)
        return recordingController.stop(
            customName = null,
            offeredTitle = offered,
            expectedSessionId = sessionId
        ).fold(
            onSuccess = { hike -> QuickSettingsToggleOutcome.StoppedSaved(hike.id) },
            onFailure = { error ->
                if (needsSaveRetry(sessionId)) {
                    QuickSettingsToggleOutcome.NeedsSaveRetry
                } else {
                    QuickSettingsToggleOutcome.Failed(error.message ?: "Unable to save hike")
                }
            }
        )
    }

    private fun needsSaveRetry(sessionId: String): Boolean {
        val state = recordingController.state.value
        return state.phase == RecordingPhase.FAILED && state.canRetrySave && state.sessionId == sessionId
    }

    private companion object {
        const val DEFAULT_WALK_TITLE = "Hike"
    }
}
