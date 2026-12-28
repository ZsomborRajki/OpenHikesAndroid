package app.openhikes.core.location

import app.openhikes.core.model.RecordingPhase
import kotlinx.coroutines.flow.first

/**
 * An outside question or Retry Save can arrive before the shell has read the journal.
 * Recover on a cold launch, or wait for the recovery the shell already started.
 */
suspend fun RecordingController.settleLaunchRecovery(disableAutomaticRecovery: Boolean) {
    val current = state.value
    if (!disableAutomaticRecovery && current.phase == RecordingPhase.IDLE && current.sessionId == null) {
        recoverOpenSession()
    }
    state.first { it.phase != RecordingPhase.RECOVERING }
}
