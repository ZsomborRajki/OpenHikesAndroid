package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.common.storage.isDurable
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.LiveUpdateActionTarget
import app.openhikes.core.model.RecordingPhase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async

/**
 * Carries out the buttons on hike reminders: [perform] for *Pause*, in the background, and [resume]
 * for *Resume*, with the app in front ([HikeReminderResumeScreen]).
 *
 * A reminder outlives the process that posted it, so each first settles what an earlier process left
 * open and then acts only on the outing the reminder names. An outing that is over, or a reminder
 * that names none, changes nothing: neither button ever starts an outing or acts on another one.
 */
@Singleton
class HikeReminderActionHandler @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val recordingCoordinator: QuickSettingsRecordingCoordinator,
    private val hikeReminderController: HikeReminderController,
    private val libraryStorage: LibraryStorage,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    /**
     * Pauses the recording [target] names, answering whether it is paused now. A *Resume* is refused:
     * it goes through [resume]. A recording cut off with its process comes back paused, not running.
     */
    suspend fun perform(action: HikeReminderAction, kind: HikeReminderKind, target: LiveUpdateActionTarget?): Boolean {
        val pausesRecording = action == HikeReminderAction.PAUSE && kind == HikeReminderKind.PAUSE_RECORDING
        if (!pausesRecording || target !is LiveUpdateActionTarget.Recording) return false
        recordingCoordinator.settledRecording(automaticallyResume = false)
        recordingController.pause(expectedSessionId = target.sessionId)
        val state = recordingController.state.value
        return state.sessionId == target.sessionId && state.phase == RecordingPhase.PAUSED
    }

    /**
     * Resumes the outing [target] names, if it is still paused, and answers the screen that shows
     * what came of it, or `null` when the app as it opened says as much as any screen could. The
     * outing goes on even if the activity that asked is gone by then.
     */
    suspend fun resume(target: LiveUpdateActionTarget): HikeReminderLanding? = applicationScope.async {
        val recording = recordingCoordinator.settledRecording(automaticallyResume = true)
        when (target) {
            is LiveUpdateActionTarget.Recording -> resumeRecording(target.sessionId)
            is LiveUpdateActionTarget.Walk -> resumeWalk(target, isRecording = recording.isActive)
            is LiveUpdateActionTarget.Arrival -> null
        }
    }.await()

    private suspend fun resumeRecording(sessionId: String): HikeReminderLanding? {
        recordingController.resume(expectedSessionId = sessionId)
        val state = recordingController.state.value
        val kept = state.keptRecording
        // A journal that cannot be read may be the one asked about, and the recording screen says so.
        val isKept = kept != null && (kept.sessionId == null || kept.sessionId == sessionId)
        return if (state.sessionId == sessionId || isKept) {
            HikeReminderLanding.Recording
        } else {
            pageOf(HikeId(sessionId))
        }
    }

    /** A recording outranks the trail, so a walk beside one stays paused, and its page is shown. */
    private suspend fun resumeWalk(target: LiveUpdateActionTarget.Walk, isRecording: Boolean): HikeReminderLanding? {
        if (!isRecording) trailWalkController.resume(target.walkKey, target.walkId)
        val isOver = !trailWalkController.sessionState.value.isWalkActive
        if (isOver && libraryStorage.isDurable()) hikeReminderController.walkDidResumeOrEnd()
        return if (isOver) pageOf(target.hikeId) else HikeReminderLanding.Hike(target.hikeId)
    }

    /**
     * The page of a hike that is no longer under way. It says so of a hike no longer in the library,
     * which the stand-in of a launch that could not open the library knows nothing about.
     */
    private suspend fun pageOf(hikeId: HikeId): HikeReminderLanding? =
        HikeReminderLanding.Hike(hikeId).takeIf { libraryStorage.isDurable() }
}
