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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/**
 * Carries out the buttons on hike reminders: [perform] for *Pause*, in the background, and
 * [requestResume] for *Resume*, with the app in front ([HikeReminderResumeScreen]).
 *
 * A reminder outlives the process that posted it, so each first settles what an earlier process left
 * open and then acts only on the outing the reminder names. An outing that is over, or a reminder
 * that names none, changes nothing: neither button ever starts an outing or acts on another one. An
 * earlier process that left another recording open is not settled here at all, but by the app's own
 * start, as if no reminder had been tapped.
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
    private val landingState = MutableStateFlow<HikeReminderLanding?>(null)

    /**
     * The screen for what came of a [requestResume], until one has opened it ([consumeLanding]): it
     * waits here because the activity that asked may be gone by then, for one a rotation alone made.
     */
    val landing: StateFlow<HikeReminderLanding?> = landingState.asStateFlow()

    /** Takes the [landing], for the activity about to open it. */
    fun consumeLanding(): HikeReminderLanding? = landingState.getAndUpdate { null }

    /**
     * Pauses the recording [target] names, answering whether it is paused now, on disk too. A *Resume*
     * is refused: it goes through [requestResume]. A recording cut off with its process comes back
     * paused, not running.
     */
    suspend fun perform(action: HikeReminderAction, kind: HikeReminderKind, target: LiveUpdateActionTarget?): Boolean {
        val pausesRecording = action == HikeReminderAction.PAUSE && kind == HikeReminderKind.PAUSE_RECORDING
        val isItsOwn = target is LiveUpdateActionTarget.Recording && !isAnotherRecordingLeftOpen(target)
        if (!pausesRecording || !isItsOwn) return false
        recordingCoordinator.settledRecording(automaticallyResume = false)
        recordingController.pause(expectedSessionId = target.sessionId)
        recordingController.flushJournal()
        val state = recordingController.state.value
        return state.sessionId == target.sessionId && state.phase == RecordingPhase.PAUSED
    }

    /** Resumes the outing [target] names, if it is still paused, and then answers with a [landing]. */
    fun requestResume(target: LiveUpdateActionTarget) {
        applicationScope.launch {
            resume(target)?.let { landingState.value = it }
        }
    }

    /** See [requestResume]; `null` when the app as it opened says as much as any screen could. */
    internal suspend fun resume(target: LiveUpdateActionTarget): HikeReminderLanding? {
        if (isAnotherRecordingLeftOpen(target)) return target.hikeId?.let { pageOf(it) }
        val recording = recordingCoordinator.settledRecording(automaticallyResume = true)
        return when (target) {
            is LiveUpdateActionTarget.Recording -> resumeRecording(target.sessionId)
            is LiveUpdateActionTarget.Walk -> resumeWalk(target, isRecording = recording.isActive)
            is LiveUpdateActionTarget.Arrival -> null
        }
    }

    private suspend fun isAnotherRecordingLeftOpen(target: LiveUpdateActionTarget): Boolean {
        val leftOpen = recordingController.unrecoveredSessionId()
        return leftOpen != null && leftOpen != (target as? LiveUpdateActionTarget.Recording)?.sessionId
    }

    private suspend fun resumeRecording(sessionId: String): HikeReminderLanding? {
        // Broken off by an earlier try, it is paused again first, as *Try Again* on its screen does.
        if (recordingController.state.value.sessionId == sessionId) recordingController.dismissFailure()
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

    /** A recording outranks the trail, so a walk beside one does not go on, and its page is shown. */
    private suspend fun resumeWalk(target: LiveUpdateActionTarget.Walk, isRecording: Boolean): HikeReminderLanding? {
        val change = if (isRecording) null else trailWalkController.resume(target.walkKey, target.walkId)
        val session = trailWalkController.sessionState.value
        val isOver = !session.isWalkActive
        if (isOver && libraryStorage.isDurable()) hikeReminderController.walkDidResumeOrEnd()
        // What the walk lacks of location access, the page says by itself.
        val isRefused = change == TrailWalkPhaseChange.REFUSED && session.permissionIssue == null
        return if (isOver) pageOf(target.hikeId) else HikeReminderLanding.Hike(target.hikeId, isRefused)
    }

    /**
     * The page of a hike that is no longer under way. It says so of a hike no longer in the library,
     * which the stand-in of a launch that could not open the library knows nothing about.
     */
    private suspend fun pageOf(hikeId: HikeId): HikeReminderLanding? =
        HikeReminderLanding.Hike(hikeId).takeIf { libraryStorage.isDurable() }

    private val LiveUpdateActionTarget.hikeId: HikeId?
        get() = when (this) {
            is LiveUpdateActionTarget.Recording -> HikeId(sessionId)
            is LiveUpdateActionTarget.Walk -> hikeId
            is LiveUpdateActionTarget.Arrival -> null
        }
}
