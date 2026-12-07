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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Publishes throttled [SharedRecordingSnapshot] updates from [RecordingController] into
 * [WidgetSnapshotStore] and notifies [WidgetUpdateDispatcher] for both home screen widgets and
 * the Quick Settings tile.
 */
@Singleton
class RecordingWidgetSync @Inject constructor(
    private val recordingController: RecordingController,
    private val snapshotStore: WidgetSnapshotStore,
    private val updateDispatcher: WidgetUpdateDispatcher,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val started = AtomicBoolean(false)
    private val publishMutex = Mutex()
    private var lastSessionId: String? = null
    private var lastPhase: RecordingPhase = RecordingPhase.IDLE
    private var lastPublishedPointCount: Int = 0
    private var lastSnapshotAtMillis: Long? = null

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
    }

    internal suspend fun handleUpdate(input: RecordingSyncInput) = publishMutex.withLock {
        val state = input.state
        val sessionId = state.sessionId
        val phaseChanged = state.phase != lastPhase || sessionId != lastSessionId

        if (state.phase == RecordingPhase.IDLE || sessionId == null) {
            handleInactive(phaseChanged)
            return@withLock
        }

        if (state.phase == RecordingPhase.SAVING || state.phase == RecordingPhase.RECOVERING) {
            lastSessionId = sessionId
            lastPhase = state.phase
            if (phaseChanged) {
                updateDispatcher.requestQuickSettingsTileUpdate()
            }
            return@withLock
        }

        val now = clock.nowEpochMillis()
        val firstPoint = input.stats.pointCount >= 1 && lastPublishedPointCount == 0
        if (shouldPublishSnapshot(phaseChanged = phaseChanged, firstPoint = firstPoint, nowEpochMillis = now)) {
            publishRecordingSnapshot(
                input = input,
                sessionId = sessionId,
                nowEpochMillis = now,
                phaseChanged = phaseChanged,
                firstPoint = firstPoint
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
        phaseChanged: Boolean,
        firstPoint: Boolean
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
            isCapturingFixes = state.isCapturingFixes,
            updatedAtEpochMillis = nowEpochMillis
        )
        snapshotStore.saveRecording(snapshot)
        lastSessionId = sessionId
        lastPhase = state.phase
        lastPublishedPointCount = input.stats.pointCount
        lastSnapshotAtMillis = nowEpochMillis

        if (phaseChanged || firstPoint) {
            updateDispatcher.requestTrailWidgetUpdate()
        }
        if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    private suspend fun handleInactive(phaseChanged: Boolean) {
        val previousSession = lastSessionId
        lastSessionId = null
        lastPhase = RecordingPhase.IDLE
        lastPublishedPointCount = 0
        lastSnapshotAtMillis = null
        if (previousSession != null) {
            snapshotStore.clearRecording(previousSession)
            updateDispatcher.requestTrailWidgetUpdate()
            updateDispatcher.requestQuickSettingsTileUpdate()
        } else if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    internal data class RecordingSyncInput(
        val state: RecordingSessionState,
        val stats: RecordingStatsSnapshot,
        val trace: RecordingTraceSnapshot
    )
}
