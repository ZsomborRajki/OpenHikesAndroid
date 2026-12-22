package app.openhikes.watch

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.location.QuickSettingsRecordingCoordinator
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.QuickSettingsToggleOutcome
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchMirrorTrigger
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.model.WatchRecordingCommand
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps a paired watch's picture of this phone's recording current, and turns a button on the
 * watch into a call on the recorder.
 *
 * The watch is one more surface on the phone's single [RecordingController], beside the Live
 * Update, the Quick Settings tile, and the home screen widget. It drives the recorder through the
 * same trusted paths they use: pause and resume go to the controller with the session they were
 * pressed against, and Stop goes through [QuickSettingsRecordingCoordinator.stopActiveRecording],
 * so a short hike with keepsakes is never discarded from a wrist. There is no exported component:
 * messages arrive through a listener registered while this process runs, which it always does
 * while a recording does, and the Data Layer delivers only from OpenHikes on the hiker's own paired
 * watch, signed with the same key.
 *
 * When to send is [WatchMirrorPublication]'s decision, timed in elapsed realtime, so a phone whose
 * wall clock is changed keeps sending. The resulting state is read back after a
 * command rather than assumed from it, because the recorder can refuse by moving to a phase rather
 * than by failing.
 */
@Singleton
class WatchRecordingMirror @Inject constructor(
    private val link: WearableMessageLink,
    private val recordingController: RecordingController,
    private val stopCoordinator: QuickSettingsRecordingCoordinator,
    private val userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val publicationMutex = Mutex()
    private var publication = WatchMirrorPublication()
    private val lastReadingAt = AtomicLong()

    @Volatile
    private var distanceUnit = DistanceUnit.METRIC

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            link.messages.collect { message -> applicationScope.launch { handle(message) } }
        }
        applicationScope.launch {
            userSettingsRepository.userSettings
                .catch { error -> if (error !is IOException) throw error }
                .map { it.distanceUnit }
                .distinctUntilChanged()
                .collect { distanceUnit = it }
        }
        applicationScope.launch {
            recordingController.state
                .map { it.mirrorKey() }
                .distinctUntilChanged()
                .collect { consider(WatchMirrorTrigger.STATE_CHANGE) }
        }
        applicationScope.launch { tickWhileRecording() }
    }

    private suspend fun tickWhileRecording() {
        recordingController.state
            .map { it.isActive }
            .distinctUntilChanged()
            .collectLatest { active ->
                // Cancelled by the next emission, so the loop ends with the recording.
                while (active) {
                    delay(WatchMirrorPublication.UPDATE_FLOOR_MILLIS)
                    consider(WatchMirrorTrigger.TICK)
                }
            }
    }

    private suspend fun handle(message: WearableMessage) {
        // A request or a press from a node that is not nearby is not answered at all: the answer
        // would carry the hike's name and figures over whatever route reaches it.
        if (!isNearby(message.sourceNodeId)) return
        when (message.path) {
            WatchLinkPaths.RECORDING_REQUEST -> if (WatchLinkCodec.isRecordingRequest(message.payload)) {
                consider(WatchMirrorTrigger.WATCH_REQUEST)
            }
            WatchLinkPaths.COMMAND -> WatchLinkCodec.decodeCommand(message.payload)?.let { command ->
                val outcome = perform(command)
                if (isNearby(message.sourceNodeId)) {
                    link.send(
                        message.sourceNodeId,
                        WatchLinkPaths.COMMAND_OUTCOME,
                        WatchLinkCodec.encodeOutcome(outcome)
                    )
                }
            }
        }
    }

    private suspend fun isNearby(nodeId: String): Boolean = nodeId in link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)

    private suspend fun perform(command: WatchRecordingCommand): WatchCommandOutcome {
        val state = recordingController.state.value
        val sessionId = state.sessionId
        val refusal = state.refusal() ?: when {
            // The press was made on a reading of another recording, or of none: act on nothing.
            sessionId == null || command.recordingToken != sessionId -> WatchCommandRefusal.RECORDING_CHANGED
            else -> act(command.action, state, sessionId)
        }
        // A reply is not proof the watch received this state: send it again on the next check.
        publicationMutex.withLock { publication = publication.afterCommand() }
        return WatchCommandOutcome(
            commandId = command.id,
            recording = currentReading().first,
            refusal = refusal
        )
    }

    private suspend fun act(
        action: WatchRecordingAction,
        state: RecordingSessionState,
        sessionId: String
    ): WatchCommandRefusal? = when (action) {
        WatchRecordingAction.PAUSE -> {
            if (state.phase.isCapturingFixes) recordingController.pause(expectedSessionId = sessionId)
            null
        }
        WatchRecordingAction.RESUME -> {
            if (state.phase == RecordingPhase.PAUSED) recordingController.resume(expectedSessionId = sessionId)
            // With the app closed Android can refuse it; opened on the phone, the hike goes on there.
            WatchCommandRefusal.FINISH_ON_PHONE.takeIf {
                recordingController.state.value.failure == RecordingFailure.ResumeRefused
            }
        }
        WatchRecordingAction.STOP -> stopCoordinator.stopActiveRecording(expectedSessionId = sessionId).refusal()
    }

    private suspend fun consider(trigger: WatchMirrorTrigger) {
        publicationMutex.withLock {
            val now = clock.monotonicMillis()
            if (trigger == WatchMirrorTrigger.WATCH_REQUEST) {
                publication = publication.watchRequested(now)
            }
            val (reading, sessionId) = currentReading()
            publication = publication.observed(reading)
            if (!publication.shouldPublish(reading, sessionId, now, trigger)) return
            val peers = link.nearbyPeers(WatchLinkPaths.WATCH_CAPABILITY)
            // An idle reading can release the watch's outbox. Drop it if the phone started
            // another recording during peer discovery. The state change publishes the new one.
            val recordingResumed = !reading.isActive && recordingController.state.value.mirrorKey().state.isActive
            if (peers.isEmpty() || recordingResumed) return
            val marked = reading.copy(recordingEnded = publication.marksRecordingEnd(reading))
            val payload = WatchLinkCodec.encodeRecording(marked)
            val delivered = peers.map { peer -> link.send(peer, WatchLinkPaths.RECORDING, payload) }.any { it }
            if (delivered) {
                publication = publication.published(reading, sessionId, now)
            }
        }
    }

    /**
     * The next reading's time, always after the one before: the watch keeps the later of two
     * readings, so one taken after the phone's clock was put back must not look older. A new process
     * starts from the wall clock again: until that passes the last reading sent before the change,
     * the watch drops what it sends.
     */
    private fun nextReadingAt(): Long = lastReadingAt.updateAndGet { last -> maxOf(clock.nowEpochMillis(), last + 1L) }

    private fun currentReading(): Pair<WatchPhoneRecording, String?> {
        val readAt = nextReadingAt()
        val state = recordingController.state.value
        val watchState = WatchPhoneRecordingState.fromPhase(state.phase, hasSession = state.sessionId != null)
        if (!watchState.isActive) return WatchPhoneRecording.idle(readAt) to null
        val stats = recordingController.stats.value
        val reading = WatchPhoneRecording(
            state = watchState,
            elapsedSeconds = recordingController.elapsedSeconds(),
            distanceMeters = stats.distanceMeters,
            distanceUnit = distanceUnit,
            trailName = stats.currentTrail?.name,
            isTrailNameStale = stats.isCurrentTrailStale,
            isAutoPaused = state.isAutoPaused,
            updatedAtEpochMillis = readAt,
            recordingToken = state.sessionId
        )
        return reading to state.sessionId
    }

    private data class MirrorKey(val sessionId: String?, val state: WatchPhoneRecordingState, val isAutoPaused: Boolean)

    private fun RecordingSessionState.mirrorKey(): MirrorKey = MirrorKey(
        sessionId = sessionId,
        state = WatchPhoneRecordingState.fromPhase(phase, hasSession = sessionId != null),
        isAutoPaused = isAutoPaused
    )

    /** Why the recorder cannot take a button right now, or `null` when it can. */
    private fun RecordingSessionState.refusal(): WatchCommandRefusal? = when {
        phase == RecordingPhase.SAVING || phase == RecordingPhase.RECOVERING -> WatchCommandRefusal.BUSY_FINISHING
        sessionId == null || phase == RecordingPhase.IDLE -> WatchCommandRefusal.NO_ACTIVE_RECORDING
        phase == RecordingPhase.FAILED -> WatchCommandRefusal.FINISH_ON_PHONE
        else -> null
    }

    private fun QuickSettingsToggleOutcome.refusal(): WatchCommandRefusal? = when (this) {
        is QuickSettingsToggleOutcome.StoppedSaved,
        QuickSettingsToggleOutcome.StoppedEmpty,
        QuickSettingsToggleOutcome.AlreadyStopped -> null
        // Stopped, but not saved as the watch's Stop said it would be.
        QuickSettingsToggleOutcome.StoppedKept -> WatchCommandRefusal.KEPT_UNSAVED
        QuickSettingsToggleOutcome.BusyFinishing -> WatchCommandRefusal.BUSY_FINISHING
        QuickSettingsToggleOutcome.RecordingChanged -> WatchCommandRefusal.RECORDING_CHANGED
        QuickSettingsToggleOutcome.NeedsDiscardConfirmation,
        QuickSettingsToggleOutcome.NeedsSaveRetry,
        QuickSettingsToggleOutcome.NeedsDiscardRetry,
        QuickSettingsToggleOutcome.NeedsForegroundStart,
        is QuickSettingsToggleOutcome.NeedsWalkEndConfirmation,
        is QuickSettingsToggleOutcome.Failed -> WatchCommandRefusal.FINISH_ON_PHONE
    }
}
