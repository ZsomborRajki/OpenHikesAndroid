package app.openhikes.core.location

import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import kotlinx.coroutines.CancellationException

/**
 * The pause a recording waits in while Location is switched off on the phone, which it ends by
 * itself ([RecordingLifecycleSupport.locationCameBack]). The ground walked meanwhile was not seen,
 * so it is neither distance nor trail ([app.openhikes.core.model.RouteBoundary]), and its time is in
 * no saved figure. The request for fixes stays with Android, which answers it again once Location
 * is on.
 */
@Suppress("LongParameterList")
internal class RecordingLocationOffPause(
    private val runtime: RecordingSessionRuntime,
    private val autoPauseSupport: RecordingAutoPauseSupport,
    private val liveTrailMatcher: RecordingLiveTrailMatcher,
    private val hikeReminderController: HikeReminderController,
    private val locationFeed: LocationFeed,
    private val motionFeed: MotionFeed,
    private val barometerFeed: BarometerFeed,
    private val journal: TrackJournal,
    private val journalQueue: SerialTaskQueue
) {
    /** For a recording whose request for fixes was just taken: its sensors start, or it waits when Location is off. */
    fun startSensorsOrBegin(atMillis: Long) {
        if (locationFeed.isLocationOff.value) {
            begin(atMillis)
        } else {
            motionFeed.start()
            barometerFeed.start()
        }
    }

    /** Location went off at [sinceEpochMillis]. An Auto-Pause becomes this pause, from when the hiker stopped. */
    fun begin(sinceEpochMillis: Long) {
        val current = runtime.stateFlow.value
        if (!current.isCapturingFixes && !autoPauseSupport.isAutoPaused) return
        // Back while this waited for its turn: a fix may be kept already, and there is nothing to wait for.
        if (!locationFeed.isLocationOff.value) return
        val lastPointAtMillis = runtime.lastAcceptedPoint?.timestampEpochMillis ?: 0L
        autoPauseSupport.reset()
        hikeReminderController.recordingAutoPauseDidEnd()
        liveTrailMatcher.cancelLiveMatching(clearWindow = false)
        liveTrailMatcher.cancelPrefetches()
        runtime.stateFlow.value = current.copy(
            phase = RecordingPhase.PAUSED,
            isAutoPaused = false,
            isLocationOff = true,
            // "Recording resumed after restart" would no longer be so.
            recoveryState = RecordingRecoveryState.Absent
        )
        motionFeed.stop()
        barometerFeed.stop()
        runtime.publishLiveUpdate(runtime.stateFlow.value, runtime.statsFlow.value)
        pauseJournal(maxOf(sinceEpochMillis, lastPointAtMillis))
    }

    /**
     * Opens the journal's pause at [atMillis]; one that is open already goes on. A recording just
     * recovered [reopens] its journal first, which recovery only reads.
     */
    fun pauseJournal(atMillis: Long, reopens: Boolean = false) {
        journalQueue.enqueue {
            try {
                if (reopens) journal.reopenForAppending()
                journal.pause(atMillis)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: TrackJournalException) {
                runtime.fail(RecordingFailure.Storage(error.message ?: "Pause failed"))
            }
        }
    }
}
