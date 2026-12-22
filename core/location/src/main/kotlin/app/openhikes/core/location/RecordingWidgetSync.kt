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
 * minute the clock turns ([MinuteTicks]) that has new figures to show, when a Trail or Trail Stats
 * widget is placed: so a widget being looked at is at most a minute behind the recording. Each such
 * write draws both widgets: the Trail Stats widget, which is drawn each minute for its clock
 * anyway, and the Trail widget, which a recording otherwise draws only at those moments. With no
 * widget placed nothing is written by the minute, since only the widgets read the figures (the
 * Quick Settings tile reads only whether a recording captures fixes, written with each phase); a
 * widget placed later writes the latest figures as it is first drawn ([catchUpForWidget]).
 *
 * **With the screen off.** Android's minute is an alarm that does not wake the device: while the
 * screen is off it is held back, with the device's other such alarms, until an alarm that wakes
 * the device goes off or for up to two minutes (fifteen once the screen has been off five minutes, an hour
 * once it has been off thirty), so in a pocket the widgets are written and drawn only every few
 * minutes. When the screen comes on, Android sends the minute at once, so the widget is written
 * and drawn as the hiker wakes the phone: it can show figures from before the screen came on only
 * for the moment the drawing takes, never until the next minute.
 *
 * Should the minutes not arrive at all, a new fix still writes a snapshot once
 * [TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS] of elapsed realtime has passed since the last.
 *
 * **The clock turns with the minute.** The Trail Stats widget leads a recording with its clock in
 * whole minutes. So while the recording captures fixes, and its foreground service keeps the
 * process alive, each new minute draws that widget again, from a snapshot written then when there
 * is anything new, or from the one already written. A paused recording leads with the word Paused
 * instead, and is not redrawn by the minute. The widget runs that clock on, and tells when the
 * recording started, from the wall-clock time of the snapshot, so a wall clock changed since counts
 * as something new, also for a hiker standing still and for a paused recording, and is written as
 * soon as Android says so ([onWallClockChanged]).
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
    private var lastPublishedTraceRevision: Long = 0L
    private var lastSnapshotAtElapsedMillis: Long? = null
    private var lastSnapshotWallClockAtBoot: Long = 0L
    private var reconciledSettledIdle: Boolean = false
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

        if (state.phase == RecordingPhase.SAVING || state.phase == RecordingPhase.RECOVERING) {
            if (sessionId != null) {
                lastSessionId = sessionId
            }
            reconciledSettledIdle = false
            lastPhase = state.phase
            // The recording stopped capturing: a minute waiting on the lock has nothing to write.
            latestInput = null
            if (phaseChanged) {
                updateDispatcher.requestQuickSettingsTileUpdate()
            }
            return@withLock
        }

        if (state.phase == RecordingPhase.IDLE || sessionId == null) {
            handleInactive(state = state, phaseChanged = phaseChanged)
            return@withLock
        }

        reconciledSettledIdle = false
        latestInput = input
        val now = clock.nowEpochMillis()
        val pointCount = input.stats.pointCount
        val firstPoint = pointCount >= 1 && lastPublishedPointCount == 0
        // The line's points, not the count: the recording updates its figures before its line,
        // so the count reaches two one update before the line has a second point to draw.
        val linePoints = input.trace.pointCount
        val firstLine = linePoints >= 2 && lastPublishedLinePoints < 2
        val firstToDraw = firstPoint || firstLine
        if (phaseChanged || firstToDraw || backstopElapsed()) {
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
     * from the ones written and a trail widget is placed, which draws both widgets, or else only
     * redraws the Trail Stats widget's clock.
     */
    internal suspend fun onMinuteTick() {
        if (!writeLatestFigures(onlyForPlacedWidget = true)) updateDispatcher.requestRecordingClockRedraw()
    }

    /**
     * A trail widget starting to draw: writes the latest figures of a recording capturing fixes if
     * they are newer than the ones written, so a widget placed while no other was, and the minute
     * wrote nothing, shows the walk as it is rather than as it was at the last phase change.
     */
    suspend fun catchUpForWidget() {
        writeLatestFigures(onlyForPlacedWidget = false)
    }

    /** The wall clock was changed: writes the snapshot on it, unless one was since. Whether it wrote. */
    internal suspend fun onWallClockChanged(): Boolean = writeLatestFigures(onlyForPlacedWidget = true)

    private suspend fun writeLatestFigures(onlyForPlacedWidget: Boolean): Boolean = publishMutex.withLock {
        val input = latestInput ?: return@withLock false
        val state = input.state
        val sessionId = state.sessionId ?: return@withLock false
        // Only figures of the session and phase last written: a minute that waited on the lock
        // while the recording moved on (Stop saving it, a recovery) never writes the phase it left.
        val current = sessionId == lastSessionId && state.phase == lastPhase
        val publishing = current &&
            (wallClockChanged() || (state.isCapturingFixes && hasNewFigures(input))) &&
            (!onlyForPlacedWidget || updateDispatcher.isTrailWidgetPlaced())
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

    private fun hasNewFigures(input: RecordingSyncInput): Boolean = input.stats.pointCount != lastPublishedPointCount ||
        input.stats.distanceMeters != lastPublishedDistanceMeters ||
        input.trace.pointCount != lastPublishedLinePoints ||
        input.trace.revision != lastPublishedTraceRevision

    /** Whether the wall clock was changed since the last snapshot. */
    private fun wallClockChanged(): Boolean =
        lastSnapshotAtElapsedMillis != null && clock.wallClockShiftSince(lastSnapshotWallClockAtBoot) != 0L

    private fun backstopElapsed(): Boolean {
        val previous = lastSnapshotAtElapsedMillis ?: return true
        return clock.monotonicMillis() - previous >= TrailWidgetPolicy.RECORDING_SNAPSHOT_BACKSTOP_MILLIS
    }

    private suspend fun publishRecordingSnapshot(
        input: RecordingSyncInput,
        sessionId: String,
        nowEpochMillis: Long,
        phaseChanged: Boolean
    ) {
        val state = input.state
        // Beside nowEpochMillis, before the line takes its time.
        val nowElapsedMillis = clock.monotonicMillis()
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
        lastPublishedLinePoints = input.trace.pointCount
        lastPublishedTraceRevision = input.trace.revision
        lastSnapshotAtElapsedMillis = nowElapsedMillis
        lastSnapshotWallClockAtBoot = nowEpochMillis - nowElapsedMillis

        updateDispatcher.requestTrailWidgetUpdate()
        if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    /**
     * No recording under way. One this process wrote is cleared from the widgets. So, once each
     * time recovery or a recording settles to [RecordingPhase.IDLE] (a hike kept unsaved
     * included), is whatever snapshot is still stored: one an earlier process wrote and never
     * cleared, even when the session this process saw recovering was another. Before recovery
     * settles, an earlier process's snapshot may yet be the recording a recovery brings back, and
     * is left alone.
     */
    private suspend fun handleInactive(state: RecordingSessionState, phaseChanged: Boolean) {
        val previousSession = lastSessionId
        lastSessionId = null
        lastPhase = state.phase
        lastPublishedPointCount = 0
        lastPublishedDistanceMeters = 0.0
        lastPublishedLinePoints = 0
        lastPublishedTraceRevision = 0L
        lastSnapshotAtElapsedMillis = null
        latestInput = null
        val settledInactive = isSettledInactive(state)
        if (!settledInactive) reconciledSettledIdle = false
        var cleared = false
        if (previousSession != null) {
            snapshotStore.clearRecording(previousSession)
            cleared = true
        }
        if (settledInactive && !reconciledSettledIdle && reconcileStoredSnapshot()) {
            cleared = true
        }
        if (cleared) {
            updateDispatcher.requestTrailWidgetUpdate()
            updateDispatcher.requestQuickSettingsTileUpdate()
        } else if (phaseChanged) {
            updateDispatcher.requestQuickSettingsTileUpdate()
        }
    }

    private fun isSettledInactive(state: RecordingSessionState): Boolean = state.phase == RecordingPhase.IDLE &&
        state.sessionId == null &&
        (state.recoverySettled || state.keptRecording != null)

    /**
     * Clears a `recording.json` still stored once recovery has settled to [RecordingPhase.IDLE]
     * without an active session. Checks the live controller state before and after loading, and
     * clears only the session id it read (compare-and-delete), so a newer session racing this
     * cleanup is never removed. Runs once per settling, not on each idle update.
     */
    private suspend fun reconcileStoredSnapshot(): Boolean {
        if (!isSettledInactive(recordingController.state.value)) return false
        reconciledSettledIdle = true
        val stale = snapshotStore.loadRecording()
        return stale != null &&
            isSettledInactive(recordingController.state.value) &&
            snapshotStore.clearRecording(stale.sessionId)
    }

    internal data class RecordingSyncInput(
        val state: RecordingSessionState,
        val stats: RecordingStatsSnapshot,
        val trace: RecordingTraceSnapshot
    )
}
