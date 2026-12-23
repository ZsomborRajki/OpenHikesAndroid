package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.TrailWalkPhase
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Tells the hiker, with one notification they can dismiss, that a hike stopped by itself while
 * OpenHikes was not on screen: that it stopped, why, and that what was already saved is kept.
 * "Everything" is said only of a hike the hiker had stopped, which is on disk whole: a write that
 * failed leaves the last points in memory, and a process that ended took its last seconds with it.
 * Without the notice the ongoing notification only disappears, and the hiker walks on unrecorded.
 *
 * ## A recording that fails
 *
 * A recording that ends as [RecordingPhase.FAILED] is told of once, and only while the app is off
 * screen. On screen the recording screen and the map's activity capsule say it already, so nothing is
 * posted; a hiker who puts the phone away before the recording screen has been in front long enough
 * to be read ([onRecordingScreenSeen]) is told then. The notice goes once that screen was seen, or
 * the hiker resumed, stopped, or discarded; coming to another screen leaves it, and so does a new
 * process, until it knows what became of the recording. What the hiker's own Stop or Discard ran
 * into where they pressed it ([RecordingFailure.TooShort], [RecordingFailure.Discard]) is no
 * interruption, and neither is a refused Resume, which leaves the pause as it was. A recording that
 * was to take over from a followed trail and could not is told of
 * ([RecordingFailure.TakeOverRefused]): neither goes on.
 *
 * ## A Start that comes to nothing
 *
 * No recording came of it, and it is told of all the same, whatever the reason: a hiker who left the
 * app or only the recording screen right after the tap takes the hike for recorded. The recording
 * screen says why. On the map there is no capsule to say it, so the map asks here whether it has to
 * ([FailedStartNotice]), and goes on saying it until it was read, also after a notification: that one
 * may not have been allowed. A location question answered with no is not told of: the hiker gave that
 * answer where it was asked.
 *
 * ## A process that ended
 *
 * Android ends the process under a hike when memory runs out, when the app crashes, or when a
 * permission is taken away. [RecordingForegroundService] says when Android starts it again and the
 * hike goes on by itself; when it does not go on, [tellCutOff] tells of it. After a restart of the
 * phone or an update nothing starts the service, and [InterruptedHikeCheckReceiver] asks
 * [tellIfCutOff]. Neither changes anything on disk, so opening the app brings the hike back as at
 * any launch.
 *
 * ## Without notifications
 *
 * A hiker who does not allow them is told by the app alone, at the next look at it: the recording
 * screen, and on the map the capsule or, with no recording to show, a dialog.
 */
@Singleton
class InterruptedHikeNotice @Inject constructor(
    private val recordingController: RecordingController,
    private val trailWalkController: TrailWalkController,
    private val cutOffHikes: CutOffHikeCheck,
    private val notifier: InterruptedHikeNotifier,
    @ApplicationScope private val applicationScope: CoroutineScope
) : RecordingScreenSeen,
    FailedStartNotice {
    private val started = AtomicBoolean(false)
    private val lock = Any()
    private var isAppOnScreen = false

    /** The failure already told of, by a notification or by the recording screen. */
    private var told: Standing.Interrupted? = null

    private val failedStartUnseen = MutableStateFlow(false)
    override val isFailedStartUnseen: StateFlow<Boolean> = failedStartUnseen.asStateFlow()

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            recordingController.state
                .map { it.standing() }
                .distinctUntilChanged()
                .collect { standing ->
                    synchronized(lock) {
                        failedStartUnseen.value = standing.isFailedStart
                        settle()
                    }
                }
        }
    }

    fun onAppForegrounded() = synchronized(lock) {
        isAppOnScreen = true
        // Opening the app brings a walk back, and it goes on by itself or the map says why not.
        notifier.withdrawWalk()
    }

    fun onAppBackgrounded() = synchronized(lock) {
        isAppOnScreen = false
        settle()
    }

    override fun onRecordingScreenSeen(shown: RecordingSessionState) = synchronized(lock) {
        val seen = shown.standing()
        if (seen == recordingController.state.value.standing()) {
            told = seen as? Standing.Interrupted
            failedStartUnseen.value = false
            notifier.withdrawRecording()
            // After a restart of the phone, only the journal knows.
            if (told != null || shown.recoveryState is RecordingRecoveryState.NeedsDecision) {
                applicationScope.launch { cutOffHikes.markRecordingSeen() }
            }
        }
    }

    override fun onFailedStartSeen() = synchronized(lock) {
        val standing = recordingController.state.value.standing()
        if (standing.isFailedStart) {
            told = standing as? Standing.Interrupted
            failedStartUnseen.value = false
            notifier.withdrawRecording()
        }
    }

    /** Looks for a hike an ended process left under way, and tells of it. */
    suspend fun tellIfCutOff() {
        cutOffHikes.find()?.let { tellCutOff(it.hike) }
    }

    /** Tells of [hike], unless the app is on screen or the hike is going on, or was settled, already. */
    fun tellCutOff(hike: InterruptedHike) = synchronized(lock) {
        val waits = if (hike.walkedHikeId == null) {
            // A failure since is told of as what it is.
            recordingController.state.value.standing() == Standing.Unanswered
        } else {
            !trailWalkController.sessionState.value.isGoingOn
        }
        if (waits && !isAppOnScreen) notifier.tell(hike)
    }

    private fun settle() = synchronized(lock) {
        when (val standing = recordingController.state.value.standing()) {
            is Standing.Interrupted -> if (!isAppOnScreen && standing != told) {
                told = standing
                notifier.tell(InterruptedHike(standing.why))
            }
            Standing.Unanswered -> Unit
            Standing.Settled -> {
                told = null
                notifier.withdrawRecording()
            }
        }
    }

    /** What the recording's state means for the notice. */
    private sealed interface Standing {
        data class Interrupted(val sessionId: String?, val why: HikeInterruption) : Standing

        /** A recording an earlier process left waits for the hiker's answer, or was not looked at yet. */
        data object Unanswered : Standing

        data object Settled : Standing

        /** No recording came of the Start, so nothing but this says that there is none. */
        val isFailedStart: Boolean
            get() = this is Interrupted && sessionId == null
    }

    private fun RecordingSessionState.standing(): Standing {
        val hasEnded = phase == RecordingPhase.FAILED || failure == RecordingFailure.TakeOverRefused
        val reason = if (hasEnded) failure?.interruption() else null
        val interruption = when {
            sessionId != null -> reason
            // The hiker's own answer, said where they were asked.
            reason == HikeInterruption.LOCATION_NOT_ALLOWED -> null
            else -> reason?.let { HikeInterruption.NOT_STARTED }
        }
        val waits = recoveryState is RecordingRecoveryState.NeedsDecision ||
            keptRecording != null ||
            phase == RecordingPhase.RECOVERING ||
            (phase == RecordingPhase.IDLE && !recoverySettled)
        return when {
            interruption != null -> Standing.Interrupted(sessionId, interruption)
            waits -> Standing.Unanswered
            else -> Standing.Settled
        }
    }

    private fun RecordingFailure.interruption(): HikeInterruption? = when (this) {
        RecordingFailure.LocationDenied,
        RecordingFailure.PreciseLocationRequired -> HikeInterruption.LOCATION_NOT_ALLOWED
        RecordingFailure.LocationUnavailable -> HikeInterruption.NO_LOCATION
        RecordingFailure.StartRefused -> HikeInterruption.NOT_STARTED
        RecordingFailure.TakeOverRefused -> HikeInterruption.NOT_TAKEN_OVER
        is RecordingFailure.Storage ->
            if (isPhoneFull) HikeInterruption.STORAGE_FULL else HikeInterruption.NOT_WRITTEN
        RecordingFailure.StorageUnavailable -> HikeInterruption.NOT_WRITTEN
        is RecordingFailure.Save -> HikeInterruption.NOT_SAVED
        RecordingFailure.TooShort,
        RecordingFailure.ResumeRefused,
        is RecordingFailure.Discard -> null
    }
}

/** Following, or waiting by itself for Location to come back on; not paused by the hiker. */
internal val TrailWalkSessionState.isGoingOn: Boolean
    get() = isWalkActive && (phase == TrailWalkPhase.FOLLOWING || isLocationOff)
