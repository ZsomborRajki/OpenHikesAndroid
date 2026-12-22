package app.openhikes.core.location

import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.RecordingFailure
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes background notification action buttons (`Pause` / `Resume`) without launching the UI,
 * refusing mismatched action/kind pairs cleanly. A Resume that Android refused is answered `false`
 * and leaves its reminder up, to be tapped again.
 */
@Singleton
class HikeReminderActionHandler @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController
) {
    suspend fun perform(action: HikeReminderAction, kind: HikeReminderKind): Boolean {
        if (action != kind.action) return false
        return when (kind) {
            HikeReminderKind.AFTER_DARK,
            HikeReminderKind.LEFT_THE_TRAIL,
            HikeReminderKind.LONG_AUTO_PAUSE -> false
            HikeReminderKind.PAUSE_RECORDING -> {
                recordingController.pause()
                true
            }
            HikeReminderKind.RESUME_RECORDING -> {
                recordingController.resume()
                recordingController.state.value.failure != RecordingFailure.ResumeRefused
            }
            HikeReminderKind.RESUME_WALK -> trailWalkController.resume()
        }
    }
}
