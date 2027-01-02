package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.HikeClockUse
import app.openhikes.core.common.RecordingStopName
import app.openhikes.core.model.FailedRecordingStop
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.LiveUpdateKind
import app.openhikes.core.model.LiveUpdatePayload
import app.openhikes.core.model.LiveUpdateRunState
import app.openhikes.core.model.PhotoTrailAnchor
import app.openhikes.core.model.PreparedRecording
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingElevationFilter
import app.openhikes.core.model.RecordingEnergyPolicy
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingFixWindow
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RecordingTrailContext
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.TrackJournalSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class PendingPreparedSave(
    val session: TrackJournalSession,
    val prepared: PreparedRecording,
    val title: String,
    val customName: String?
)

/**
 * FIFO serial executor chaining queued disk operations on [TrackJournal] so every task runs
 * strictly in enqueue order regardless of dispatcher scheduling.
 */
internal class SerialTaskQueue(private val scope: CoroutineScope) {
    private val lock = Any()
    private var tailJob: Job? = null

    fun enqueue(block: suspend () -> Unit): Job {
        var previous: Job?
        lateinit var job: Job
        synchronized(lock) {
            previous = tailJob
            job = scope.launch(start = CoroutineStart.LAZY) {
                previous?.join()
                block()
            }
            tailJob = job
            job.invokeOnCompletion {
                synchronized(lock) {
                    if (tailJob === job) {
                        tailJob = null
                    }
                }
            }
        }
        job.start()
        return job
    }

    suspend fun drain() {
        while (true) {
            val currentTail = synchronized(lock) { tailJob } ?: return
            currentTail.join()
            if (synchronized(lock) { tailJob === currentTail || tailJob == null }) {
                return
            }
        }
    }
}

/**
 * Shared mutable session runtime state updated exclusively on the recording engine path and
 * published through immutable [RecordingSessionState], [RecordingStatsSnapshot], and
 * [RecordingTraceSnapshot] flows.
 */
@Suppress("LongParameterList")
internal class RecordingSessionRuntime(
    val clock: HikeClock,
    private val locationFeed: LocationFeed,
    private val motionFeed: MotionFeed,
    private val barometerFeed: BarometerFeed,
    private val notificationController: LiveUpdateNotificationController,
    private val serviceBridge: RecordingServiceBridge
) {
    val stateFlow = RecordingStateFlow()
    val statsFlow = MutableStateFlow(RecordingStatsSnapshot())
    val traceFlow = MutableStateFlow(RecordingTraceSnapshot())
    val completedSaveFlow = MutableStateFlow<CompletedRecordingSave?>(null)

    var startRequested: Boolean = false
    var activeActivationId: String? = null
    var fixWindow: RecordingFixWindow? = null
    var lastAcceptedPoint: RecordingPoint? = null

    /** [app.openhikes.core.model.LocationFix.locationOffAtElapsedMillis] of the fix [lastAcceptedPoint] was. */
    var lastAcceptedLocationOffAtMillis: Long? = null
    var pendingResumeFlag: Boolean = false
    var latestMotionState: RecordingMotionState = RecordingMotionState.UNKNOWN
    var latestHorizontalAccuracyMeters: Double? = null
    var lastPowerState: DevicePowerState = DevicePowerState()
    var accumulator: RecordingDistanceAccumulator = RecordingDistanceAccumulator()
    val elevationFilter: RecordingElevationFilter = RecordingElevationFilter()
    val tracePoints: MutableList<RouteCoordinate> = ArrayList()
    val recentAcceptedPoints: ArrayDeque<RecordingPoint> = ArrayDeque()
    var pendingPreparedSave: PendingPreparedSave? = null
    var lastOfferedTitle: String? = null

    /**
     * The Stop of this session that could not be written, until the recording goes on or ends. It
     * outlives its [RecordingFailure.Storage], which the tile dismisses before it stops again and the
     * hiker may dismiss before any other Stop, the watch's included.
     */
    var failedStop: FailedRecordingStop? = null
    var currentTrail: RecordingTrailContext? = null
    var isCurrentTrailStale: Boolean = false
    var dominantTrailName: String? = null
    lateinit var displayedTraceProvider: (HikeId?, String) -> RecordingTraceSnapshot
    var onReset: (() -> Unit)? = null
    var onRecordingEnded: (() -> Unit)? = null

    /** Broken off with a [RecordingFailure]: the session may still go on, but nothing watches it now. */
    var onRecordingFailed: (() -> Unit)? = null
    var hasParkedPausedSensors: Boolean = false

    /** Published as [RecordingSessionState.libraryUnavailable] on every state, the idle one included. */
    var libraryUnavailable: Boolean = false

    /** Published as [RecordingSessionState.keptRecording]; outlives the session it ended. */
    var keptRecording: KeptRecording? = null

    /** Published as [RecordingSessionState.recoverySettled]; once true, stays true for this process. */
    var recoverySettled: Boolean = false

    /**
     * The session came back from its journal on a launch that could not open the library: a draft
     * it may have there, with photos or places, cannot be read, so it counts as holding them.
     */
    var hasUnreadableDraft: Boolean = false

    /** The seed the start under way begins with, until the session that takes it is made. */
    @Volatile
    var carriedSeed: RecordingSeed? = null

    /** The session the start under way opened: the only one it may take back. */
    var sessionOpenedByStart: String? = null

    /** The seed of a start that failed before any session took it. */
    val seedRetry = SeedRetry()
    private var carriedSeedAskedAt: Int = 0
    private var failedStarts: Int = 0

    /**
     * Hands [seed] to the start asked for at [askedAt] ([SeedRetry.markAsked]), letting go of any seed
     * an earlier start left unclaimed: every start is either that handoff's retry, passing it back in,
     * or one of its own.
     */
    fun takeSeedForStart(seed: RecordingSeed?, askedAt: Int) {
        carriedSeed = seed?.takeIf { it.points.isNotEmpty() }
        carriedSeedAskedAt = askedAt
        seedRetry.forget()
    }

    /**
     * The typed and the offered name a Stop given [customName] and [offeredTitle] saves under: its own,
     * or, when it has neither, those of the [failedStop] it follows.
     */
    fun namesForStop(customName: String?, offeredTitle: String?): Pair<String?, String?> {
        val failed = failedStop
        val hasName = !customName.isNullOrBlank() || !offeredTitle.isNullOrBlank()
        return if (failed == null || hasName) {
            customName to offeredTitle
        } else {
            failed.customName to failed.offeredTitle
        }
    }

    /** The name the hiker typed at the [failedStop], if any, unlike one it only offered. */
    fun nameTypedAtFailedStop(): String? =
        failedStop?.let { RecordingStopName.typed(it.customName.orEmpty(), it.offeredTitle) }

    fun recordRecentPoint(point: RecordingPoint) {
        synchronized(recentAcceptedPoints) {
            recentAcceptedPoints.addLast(point)
            val cutoff = point.timestampEpochMillis - PhotoTrailAnchor.RECENT_RECORDING_WINDOW_MILLIS
            while (recentAcceptedPoints.size > 1 && recentAcceptedPoints.first().timestampEpochMillis < cutoff) {
                recentAcceptedPoints.removeFirst()
            }
        }
    }

    /** Where the hiker was at [shutterEpochMillis], a time the camera took from the device's wall clock. */
    fun photoCoordinateAt(shutterEpochMillis: Long?): GeoCoordinate? {
        val snapshot = synchronized(recentAcceptedPoints) { recentAcceptedPoints.toList() }
        return PhotoTrailAnchor.recordingCoordinate(
            shutterEpochMillis = shutterEpochMillis?.let(clock::fromWallClock),
            recent = snapshot,
            latest = lastAcceptedPoint
        )
    }

    fun elapsedSeconds(): Double {
        val startedAt = stateFlow.value.sessionStartedAtEpochMillis ?: return 0.0
        return (clock.nowEpochMillis() - startedAt).coerceAtLeast(0L) / MILLIS_PER_SECOND
    }

    fun computeEnergyProfile(isAutoPaused: Boolean): RecordingEnergyProfile = RecordingEnergyPolicy.profile(
        RecordingEnergyPolicy.Conditions(
            isLowPowerModeEnabled = lastPowerState.isPowerSaveMode,
            thermalSeverity = lastPowerState.thermalSeverity,
            isStationary = accumulator.isStationary,
            isAutoPaused = isAutoPaused
        )
    )

    /** Publishes the [profile] Android has just taken a location request for. */
    fun publishEnergyProfile(profile: RecordingEnergyProfile) {
        val current = stateFlow.value
        val next = current.copy(
            energyProfile = profile,
            isLocationConfirmed = current.isCapturingFixes,
            hasRun = current.hasRun || current.isCapturingFixes
        )
        if (next != current) stateFlow.value = next
    }

    fun appendTracePoint(coordinate: RouteCoordinate) {
        tracePoints.add(coordinate)
    }

    fun clearTracePoints() {
        tracePoints.clear()
    }

    fun rebuildLiveState(points: List<RecordingPoint>) {
        accumulator = RecordingDistanceAccumulator()
        tracePoints.clear()
        synchronized(recentAcceptedPoints) { recentAcceptedPoints.clear() }
        for (point in points) {
            accumulator.append(point)
            tracePoints.add(point.toRouteCoordinate())
            recordRecentPoint(point)
        }
        // The next point begins a segment after a resume, so it does not follow the last one.
        lastAcceptedPoint = points.lastOrNull().takeUnless { pendingResumeFlag }
        latestHorizontalAccuracyMeters = points.lastOrNull()?.horizontalAccuracyMeters
        publishSnapshots()
    }

    fun publishSnapshots() {
        val currentState = stateFlow.value
        val statsSnapshot = accumulator.snapshot(
            pointCount = tracePoints.size,
            horizontalAccuracyMeters = latestHorizontalAccuracyMeters
        ).copy(
            currentTrail = currentTrail,
            isCurrentTrailStale = isCurrentTrailStale,
            dominantTrailName = dominantTrailName
        )
        statsFlow.value = statsSnapshot
        val hikeId = currentState.sessionId?.let(::HikeId)
        traceFlow.value = displayedTraceProvider(hikeId, RouteTint.DEFAULT_HEX)
        publishLiveUpdate(currentState, statsSnapshot)
    }

    fun publishLiveUpdate(currentState: RecordingSessionState, statsSnapshot: RecordingStatsSnapshot) {
        val sessionId = currentState.sessionId ?: return
        val runState = when (currentState.phase) {
            RecordingPhase.WAITING_FOR_FIX -> LiveUpdateRunState.FINDING_GPS
            RecordingPhase.RECORDING -> LiveUpdateRunState.RECORDING
            RecordingPhase.PAUSED -> when {
                currentState.isLocationOff -> LiveUpdateRunState.LOCATION_OFF
                currentState.isAutoPaused -> LiveUpdateRunState.AUTO_PAUSED
                else -> LiveUpdateRunState.PAUSED
            }
            RecordingPhase.SAVING -> LiveUpdateRunState.SAVING
            RecordingPhase.IDLE,
            RecordingPhase.RECOVERING,
            RecordingPhase.FAILED -> return
        }
        val title = currentState.draftTitle.orEmpty()
        notificationController.onRecordingUpdate(
            LiveUpdatePayload(
                kind = LiveUpdateKind.RECORDING,
                sessionId = sessionId,
                title = title,
                runState = runState,
                distanceMeters = statsSnapshot.distanceMeters,
                elevationGainMeters = statsSnapshot.elevationGainMeters,
                timerStartEpochMillis = currentState.sessionStartedAtEpochMillis?.let(clock::toWallClock)
            )
        )
    }

    /**
     * Runs [write], a write of the recording under way to its journal, and answers whether the
     * recording goes on. One that failed ends it only when the journal keeps nothing to try again
     * ([TrackJournalException.isKeptForRetry]): retries that run out end it later, through
     * [TrackJournal.backgroundFlushFailures].
     */
    suspend fun writeJournal(failureDetail: String, write: suspend () -> Unit): Boolean = try {
        write()
        true
    } catch (error: TrackJournalException) {
        if (!error.isKeptForRetry) fail(error.toStorageFailure(failureDetail))
        error.isKeptForRetry
    }

    fun fail(failure: RecordingFailure, endLocationUpdates: Boolean = true) {
        if (endLocationUpdates) {
            locationFeed.stopUpdates()
            motionFeed.stop()
            barometerFeed.stop()
        }
        startRequested = false
        val previous = stateFlow.value
        if (previous.sessionId == null) {
            // A start that failed before a session took its seed keeps it for a retry.
            carriedSeed?.let { seedRetry.keep(it, carriedSeedAskedAt) }
        }
        carriedSeed = null
        stateFlow.value = previous.copy(
            phase = RecordingPhase.FAILED,
            isAutoPaused = false,
            isLocationOff = false,
            failure = failure,
            canRetrySave = pendingPreparedSave != null,
            failedStartId = if (previous.sessionId == null) ++failedStarts else null
        )
        notificationController.endRecording()
        onRecordingFailed?.invoke()
        serviceBridge.stopService()
    }

    fun resetSession(preserveCompletedSave: Boolean = false) {
        locationFeed.stopUpdates()
        motionFeed.stop()
        barometerFeed.stop()
        elevationFilter.reset()
        onReset?.invoke()
        onRecordingEnded?.invoke()
        hasParkedPausedSensors = false
        startRequested = false
        carriedSeed = null
        activeActivationId = null
        fixWindow = null
        lastAcceptedPoint = null
        pendingResumeFlag = false
        latestMotionState = RecordingMotionState.UNKNOWN
        latestHorizontalAccuracyMeters = null
        accumulator = RecordingDistanceAccumulator()
        tracePoints.clear()
        synchronized(recentAcceptedPoints) { recentAcceptedPoints.clear() }
        pendingPreparedSave = null
        lastOfferedTitle = null
        failedStop = null
        currentTrail = null
        isCurrentTrailStale = false
        dominantTrailName = null
        hasUnreadableDraft = false
        if (!preserveCompletedSave) {
            completedSaveFlow.value = null
        }
        stateFlow.value = RecordingSessionState(
            libraryUnavailable = libraryUnavailable,
            keptRecording = keptRecording,
            recoverySettled = recoverySettled
        )
        statsFlow.value = RecordingStatsSnapshot()
        traceFlow.value = RecordingTraceSnapshot()
        notificationController.endRecording()
        serviceBridge.stopService()
        clock.release(HikeClockUse.RECORDING)
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1000.0
    }
}
