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
 * Publishes a recording's [SharedRecordingSnapshot] from [RecordingController] into
 * [WidgetSnapshotStore] and notifies [WidgetUpdateDispatcher] for both home screen widgets and
 * the Quick Settings tile.
 *
 * **When a snapshot is written.** At once for what changes what the widgets say: a new session or
 * phase (Start, Pause, Resume, Stop), the first fix, and the line's second point, which gives the
 * widget a line to draw and a distance. After that, while the recording captures fixes, at each
 * minute the clock turns ([MinuteTicks]) that has new figures to show: so a widget on a screen
 * being looked at is at most a minute behind the recording, and the widgets are drawn no more often
 * than the Trail Stats widget's clock already is. Android sends the minute only while the screen is
 * on, and at once when it comes on, so a phone in a pocket writes nothing and draws nothing, and
 * the widget is caught up as the hiker looks at it. A minute with nothing new only redraws the
 * clock.
 *
 * Should the minutes not arrive, a new fix still writes a snapshot once
 * [TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS] has passed since the last.
 *
 * **The clock turns with the minute.** The Trail Stats widget leads a recording with its clock in
 * whole minutes. So while the recording captures fixes, and its foreground service keeps the
 * process alive, each new minute draws that widget again, from a snapshot written then when there
 * is anything new, or from the one already written. A paused recording leads with the word Paused
 * instead, and is not redrawn by the minute.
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
    private var lastPublishedDistanceMeters: Double = 0.0
    private var lastPublishedLinePoints: Int = 0
    private var lastSnapshotAtMillis: Long? = null
    private var latestInput: RecordingSyncInput? = null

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
                .collect { onMinuteTick() }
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

        latestInput = input
        val now = clock.nowEpochMillis()
        val pointCount = input.stats.pointCount
        val firstPoint = pointCount >= 1 && lastPublishedPointCount == 0
        // The line's points, not the count: the recording updates its figures before its line,
        // so the count reaches two one update before the line has a second point to draw.
        val linePoints = input.trace.points.size
        val firstLine = linePoints >= 2 && lastPublishedLinePoints < 2
        val firstToDraw = firstPoint || firstLine
        if (phaseChanged || firstToDraw || backstopElapsed(now)) {
            publishRecordingSnapshot(
                input = input,
                sessionId = sessionId,
                nowEpochMillis = now,
                phaseChanged = phaseChanged
            )
        }
    }

    /**
     * A new minute while the recording captures fixes: writes the latest figures when they differ
     * from the ones written, which draws both widgets, or else only redraws the Trail Stats
     * widget's clock.
     */
    internal suspend fun onMinuteTick() {
        val wrote = publishMutex.withLock {
            // Every new session or phase was written as it came, so the latest input is of the
            // session and phase the widgets already show.
            val input = latestInput ?: return@withLock false
            val sessionId = input.state.sessionId ?: return@withLock false
            val publishing = input.state.isCapturingFixes && hasNewFigures(input)
            if (publishing) {
                publishRecordingSnapshot(
                    input = input,
                    sessionId = sessionId,
                    nowEpochMillis = clock.nowEpochMillis(),
                    phaseChanged = false
                )
            }
            publishing
        }
        if (!wrote) updateDispatcher.requestRecordingClockRedraw()
    }

    private fun hasNewFigures(input: RecordingSyncInput): Boolean = input.stats.pointCount != lastPublishedPointCount ||
        input.stats.distanceMeters != lastPublishedDistanceMeters ||
        input.trace.points.size != lastPublishedLinePoints

    private fun backstopElapsed(nowEpochMillis: Long): Boolean {
        val previous = lastSnapshotAtMillis ?: return true
        return nowEpochMillis - previous >= TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS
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
        lastPublishedDistanceMeters = input.stats.distanceMeters
        lastPublishedLinePoints = input.trace.points.size
        lastSnapshotAtMillis = nowEpochMillis

        updateDispatcher.requestTrailWidgetUpdate()
        if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    private suspend fun handleInactive(phaseChanged: Boolean) {
        val previousSession = lastSessionId
        lastSessionId = null
        lastPhase = RecordingPhase.IDLE
        lastPublishedPointCount = 0
        lastPublishedDistanceMeters = 0.0
        lastPublishedLinePoints = 0
        lastSnapshotAtMillis = null
        latestInput = null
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
