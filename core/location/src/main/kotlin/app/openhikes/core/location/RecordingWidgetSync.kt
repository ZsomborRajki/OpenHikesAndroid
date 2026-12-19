package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WidgetUpdateDispatcher
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.SharedRecordingSnapshot
import app.openhikes.core.model.TrailWidgetLineDecimator
import app.openhikes.core.model.TrailWidgetPolicy
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Publishes throttled [SharedRecordingSnapshot] updates from [RecordingController] into
 * [WidgetSnapshotStore] and notifies [WidgetUpdateDispatcher] for both home screen widgets and
 * the Quick Settings tile.
 *
 * **The clock turns with the minute.** The Trail Stats widget leads a recording with its clock in
 * whole minutes, which a snapshot written every quarter hour would leave standing. So while the
 * recording captures fixes, and its foreground service keeps the process alive, each new minute
 * asks for that widget to be drawn again from the snapshot already written: nothing is written for
 * it. A paused recording leads with the word Paused instead, and is not redrawn by the minute.
 */
@Singleton
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingWidgetSync @Inject constructor(
    private val recordingController: RecordingController,
    private val snapshotStore: WidgetSnapshotStore,
    private val updateDispatcher: WidgetUpdateDispatcher,
    private val clock: OpenHikesClock,
    private val minuteTicks: MinuteTicks,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val publishMutex = Mutex()
    private var lastSessionId: String? = null
    private var lastPhase: RecordingPhase = RecordingPhase.IDLE
    private var lastPublishedPointCount: Int = 0
    private var lastSnapshotAtMillis: Long? = null
    private var reconciledColdSnapshot: Boolean = false

    fun start() {
        if (!started.compareAndSet(false, true)) return
        applicationScope.launch {
            combine(
                recordingController.state,
                recordingController.stats,
                recordingController.trace
            ) { state, stats, trace ->
                RecordingSyncInput(state = state, stats = stats, trace = trace)
            }.collect { input ->
                handleUpdate(input)
            }
        }
        applicationScope.launch {
            recordingController.state
                .map { it.sessionId != null && it.isCapturingFixes }
                .distinctUntilChanged()
                .flatMapLatest { capturing -> if (capturing) minuteTicks.ticks else emptyFlow() }
                .collect { updateDispatcher.requestRecordingClockRedraw() }
        }
    }

    internal suspend fun handleUpdate(input: RecordingSyncInput) = publishMutex.withLock {
        val state = input.state
        val sessionId = state.sessionId
        val phaseChanged = state.phase != lastPhase || sessionId != lastSessionId

        if (state.phase == RecordingPhase.SAVING || state.phase == RecordingPhase.RECOVERING) {
            if (sessionId != null) {
                lastSessionId = sessionId
                reconciledColdSnapshot = true
            }
            lastPhase = state.phase
            if (phaseChanged) {
                updateDispatcher.requestQuickSettingsTileUpdate()
            }
            return@withLock
        }

        if (state.phase == RecordingPhase.IDLE || sessionId == null) {
            handleInactive(state = state, phaseChanged = phaseChanged)
            return@withLock
        }

        reconciledColdSnapshot = true
        val now = clock.nowEpochMillis()
        val firstPoint = input.stats.pointCount >= 1 && lastPublishedPointCount == 0
        if (shouldPublishSnapshot(phaseChanged = phaseChanged, firstPoint = firstPoint, nowEpochMillis = now)) {
            publishRecordingSnapshot(
                input = input,
                sessionId = sessionId,
                nowEpochMillis = now,
                phaseChanged = phaseChanged
            )
        }
    }

    private fun shouldPublishSnapshot(phaseChanged: Boolean, firstPoint: Boolean, nowEpochMillis: Long): Boolean {
        val previous = lastSnapshotAtMillis
        val intervalElapsed = previous == null ||
            nowEpochMillis - previous >= TrailWidgetPolicy.RECORDING_SNAPSHOT_THROTTLE_MILLIS
        return phaseChanged || firstPoint || intervalElapsed
    }

    private suspend fun publishRecordingSnapshot(
        input: RecordingSyncInput,
        sessionId: String,
        nowEpochMillis: Long,
        phaseChanged: Boolean
    ) {
        val state = input.state
        val decimated = withContext(defaultDispatcher) {
            TrailWidgetLineDecimator.decimate(input.trace.points)
        }
        val snapshot = SharedRecordingSnapshot(
            sessionId = sessionId,
            startedAtEpochMillis = state.sessionStartedAtEpochMillis ?: nowEpochMillis,
            distanceMeters = input.stats.distanceMeters,
            pointCount = input.stats.pointCount,
            polyline = decimated.polyline,
            pauseIndices = decimated.pauseIndices,
            elevationGainMeters = input.stats.elevationGainMeters,
            averageSpeedMps = input.stats.averageSpeedMps,
            elapsedSeconds = recordingController.elapsedSeconds(),
            isCapturingFixes = state.isCapturingFixes,
            updatedAtEpochMillis = nowEpochMillis
        )
        snapshotStore.saveRecording(snapshot)
        lastSessionId = sessionId
        lastPhase = state.phase
        lastPublishedPointCount = input.stats.pointCount
        lastSnapshotAtMillis = nowEpochMillis

        updateDispatcher.requestTrailWidgetUpdate()
        if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    private suspend fun handleInactive(state: RecordingSessionState, phaseChanged: Boolean) {
        val previousSession = lastSessionId
        lastSessionId = null
        lastPhase = state.phase
        lastPublishedPointCount = 0
        lastSnapshotAtMillis = null
        if (previousSession != null) {
            reconciledColdSnapshot = true
            snapshotStore.clearRecording(previousSession)
            updateDispatcher.requestTrailWidgetUpdate()
            updateDispatcher.requestQuickSettingsTileUpdate()
        } else if (state.phase == RecordingPhase.IDLE && state.recoverySettled && !reconciledColdSnapshot) {
            reconcileColdStartSnapshot()
        } else if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    /**
     * Clears a `recording.json` left behind by a prior process once recovery has settled to
     * [RecordingPhase.IDLE] without an active session. Checks the live controller state before
     * and after loading, clears only the specific stale session id so a newer session racing this
     * cleanup is never removed, and runs at most once per process.
     */
    private suspend fun reconcileColdStartSnapshot() {
        val liveBefore = recordingController.state.value
        if (liveBefore.phase != RecordingPhase.IDLE || liveBefore.sessionId != null || !liveBefore.recoverySettled) {
            return
        }
        reconciledColdSnapshot = true
        val stale = snapshotStore.loadRecording() ?: return
        val liveAfter = recordingController.state.value
        if (liveAfter.phase != RecordingPhase.IDLE || liveAfter.sessionId != null) {
            return
        }
        if (snapshotStore.clearRecording(stale.sessionId)) {
            updateDispatcher.requestTrailWidgetUpdate()
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    internal data class RecordingSyncInput(
        val state: RecordingSessionState,
        val stats: RecordingStatsSnapshot,
        val trace: RecordingTraceSnapshot
    )
}
