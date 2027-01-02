package app.openhikes.core.testing.android

import app.openhikes.core.common.RecordingStopName
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.data.RecordedHike
import app.openhikes.core.location.CompletedRecordingSave
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingSummary
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingKeptException
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.FailedRecordingStop
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RecordingDistanceAccumulator
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.RouteBorder
import app.openhikes.core.model.RouteLinePattern
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.SettledRecordingStop
import app.openhikes.core.testing.EnglishRecordingTitleWords
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deterministic [RecordingController] fake for `:feature:recording` and shell UI tests.
 *
 * It answers in each phase as the app's engine does: a start with a recording under way changes
 * nothing, Pause and Resume act only where they can, and a Stop with nothing to draw fails and
 * keeps the recording. What a Stop reads is the line ([emitTrace]), as in the app, never the point
 * count of [emitStats]. It has no library: the hike it answers with is not in a [FakeHikeRepository].
 */
@Singleton
@Suppress("TooManyFunctions")
class FakeRecordingController(
    private val defaultStartEpochMillis: Long = DEFAULT_SUGGESTED_EPOCH_MILLIS,
    private val externalScope: CoroutineScope? = null
) : RecordingController {
    @Inject
    constructor() : this(DEFAULT_SUGGESTED_EPOCH_MILLIS, null)

    private val stateFlow = MutableStateFlow(RecordingSessionState())
    private val statsFlow = MutableStateFlow(RecordingStatsSnapshot())
    private val traceFlow = MutableStateFlow(RecordingTraceSnapshot())
    private val completedSaveFlow = MutableStateFlow<CompletedRecordingSave?>(null)

    override val state: StateFlow<RecordingSessionState> = stateFlow.asStateFlow()
    override val stats: StateFlow<RecordingStatsSnapshot> = statsFlow.asStateFlow()
    override val trace: StateFlow<RecordingTraceSnapshot> = traceFlow.asStateFlow()
    override val completedSave: StateFlow<CompletedRecordingSave?> = completedSaveFlow.asStateFlow()

    var grantedFinePermission: Boolean = true
    var simulatedPhotoCoordinate: GeoCoordinate? = null
    var photoCoordinateLookup: ((Long?) -> GeoCoordinate?)? = null
    var lastPhotoCoordinateShutterMillis: Long? = null
        private set
    var holdsKeepsakesForStop: Boolean = false

    /**
     * A launch that could not open the hike library: a Stop keeps the recording rather than saving
     * it, as the real engine does, and answers [RecordingKeptException].
     */
    var keepsStopsUnsaved: Boolean = false

    /** What [recoverOpenSession] restores from the journal into an idle recorder, as a cold launch does. */
    var sessionRecoveredAtLaunch: RecordingSessionState? = null

    /** Holds [recoverOpenSession] while it looks, in [RecordingPhase.RECOVERING] as the real engine is. */
    var recoverGate: CompletableDeferred<Unit>? = null
    var nextStopStepOverride: RecordingStopStep? = null
    var nextStopFailure: Throwable? = null
    var nextDiscardFailure: Throwable? = null

    /** The next [stop] cannot be written, once: the recording stays, with the Stop still to be done. */
    var failsNextStopWrite: Boolean = false

    /** The next [resume] is refused, once, and the recording stays paused. */
    var refusesNextResume: Boolean = false
    var stopGate: CompletableDeferred<Unit>? = null
    var settledStopGate: CompletableDeferred<Unit>? = null
    var preStopGate: CompletableDeferred<Unit>? = null
    var discardGate: CompletableDeferred<Unit>? = null

    /** Fails the next [exportKeptRecording] with this, once. */
    var nextKeptExportFailure: Throwable? = null

    /** Fails the next [discardKeptRecording], once, keeping the hike as the real engine does. */
    var failsNextKeptDiscard: Boolean = false
    var keptExportCount: Int = 0
        private set
    var keptDiscardCount: Int = 0
        private set

    /**
     * Holds a save's answer after its completed save is published, as the real controller's answer
     * still has its way back to the caller's thread to make while the screen already sees the save.
     */
    var savedAnswerGate: CompletableDeferred<Unit>? = null

    var startCount: Int = 0
        private set
    var pauseCount: Int = 0
        private set
    var resumeCount: Int = 0
        private set
    var stopCount: Int = 0
        private set
    var retrySaveCount: Int = 0
        private set
    var discardCount: Int = 0
        private set
    var recoverCount: Int = 0
        private set
    var flushCount: Int = 0
        private set
    var lastCustomName: String? = null
        private set
    var lastOfferedTitle: String? = null
        private set

    /** The seed each start (or permission answer that let one through) was asked to begin with. */
    val startSeeds: MutableList<RecordingSeed?> = mutableListOf()

    override var isStartPending: Boolean = false

    override var unclaimedSeed: RecordingSeed? = null
        private set

    /** As the real engine remembers it: until the recording goes on or ends. */
    private var nameTypedAtFailedStop: String? = null
    private var sessionCounter = 1
    private var failedStarts = 0

    override fun elapsedSeconds(): Double = statsFlow.value.recordedDurationSeconds

    override fun photoCoordinateAt(shutterEpochMillis: Long?): GeoCoordinate? {
        lastPhotoCoordinateShutterMillis = shutterEpochMillis
        return photoCoordinateLookup?.invoke(shutterEpochMillis)
            ?: simulatedPhotoCoordinate
            ?: traceFlow.value.points.lastOrNull()?.coordinate
    }

    override fun consumeCompletedSave(hikeId: HikeId) {
        if (completedSaveFlow.value?.hikeId == hikeId) {
            completedSaveFlow.value = null
        }
    }

    override fun letGoOfUnclaimedWalk() {
        unclaimedSeed = null
    }

    override suspend fun start() = start(carrying = null)

    /** Counts every ask, and begins only an idle recorder's, as the real engine does. */
    override suspend fun start(carrying: RecordingSeed?) {
        startCount += 1
        startSeeds += carrying
        // A start that came to nothing is over once another is asked for.
        if (stateFlow.value.phase == RecordingPhase.FAILED && stateFlow.value.sessionId == null) resetState()
        val current = stateFlow.value
        // The journal holds a kept recording, which a new one would replace.
        if (current.phase != RecordingPhase.IDLE || current.keptRecording != null) return
        completedSaveFlow.value = null
        unclaimedSeed = null
        if (grantedFinePermission) {
            beginSession(carrying)
        } else {
            unclaimedSeed = carrying
            fail(RecordingFailure.LocationDenied)
        }
    }

    /** A walk's points come with the recording that takes it on, so it is one with a line at once. */
    private fun beginSession(carrying: RecordingSeed?) {
        val sessionId = "fake-recording-${sessionCounter++}"
        val startedAt = carrying?.startedAtEpochMillis ?: defaultStartEpochMillis
        val points = carrying?.points.orEmpty()
        val carried = RecordingDistanceAccumulator().apply { points.forEach(::append) }
        statsFlow.value = RecordingStatsSnapshot(
            distanceMeters = carried.distanceMeters,
            recordedDurationSeconds = carried.recordedDurationSeconds,
            pointCount = points.size
        )
        traceFlow.value = RecordingTraceSnapshot(
            hikeId = HikeId(sessionId),
            points = points.map(RecordingPoint::toRouteCoordinate)
        )
        stateFlow.value = RecordingSessionState(
            phase = if (points.isEmpty()) RecordingPhase.WAITING_FOR_FIX else RecordingPhase.RECORDING,
            sessionId = sessionId,
            sessionStartedAtEpochMillis = startedAt,
            draftTitle = RecordingTitle.defaultTitle(startedAt, EnglishRecordingTitleWords),
            libraryUnavailable = keepsStopsUnsaved,
            recoverySettled = true,
            isLocationConfirmed = true,
            hasRun = true
        )
    }

    /** Only a start that failed before it had a session is told apart from the next one. */
    private fun fail(failure: RecordingFailure, canRetrySave: Boolean = false) {
        val current = stateFlow.value
        stateFlow.value = current.copy(
            phase = RecordingPhase.FAILED,
            isAutoPaused = false,
            isLocationOff = false,
            failure = failure,
            canRetrySave = canRetrySave,
            failedStartId = if (current.sessionId == null) ++failedStarts else null
        )
    }

    override suspend fun onPermissionResult(grantedFine: Boolean) = onPermissionResult(grantedFine, carrying = null)

    override suspend fun onPermissionResult(grantedFine: Boolean, carrying: RecordingSeed?) {
        grantedFinePermission = grantedFine
        val current = stateFlow.value
        if (grantedFine) {
            start(carrying)
        } else if (current.sessionId == null || current.phase == RecordingPhase.WAITING_FOR_FIX) {
            if (current.sessionId == null) unclaimedSeed = carrying
            fail(RecordingFailure.LocationDenied)
        }
    }

    override suspend fun pause(expectedSessionId: String?) {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return
        pauseCount += 1
        val current = stateFlow.value
        // The app's own pause, automatic or for want of Location, becomes the hiker's.
        if (!current.isCapturingFixes && !current.isAutoPaused && !current.isLocationOff) return
        stateFlow.value = current.copy(
            phase = RecordingPhase.PAUSED,
            isAutoPaused = false,
            isLocationOff = false,
            failure = null
        )
    }

    override suspend fun resume(expectedSessionId: String?): RecordingFailure? {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return null
        resumeCount += 1
        val current = stateFlow.value
        // One that waits for Location goes on by itself once it is back, never before.
        if (current.phase == RecordingPhase.PAUSED && !current.isLocationOff) goOnUnlessRefused()
        return stateFlow.value.failure
    }

    private fun goOnUnlessRefused() {
        val resumedPhase = if (traceFlow.value.pointCount > 0) {
            RecordingPhase.RECORDING
        } else {
            RecordingPhase.WAITING_FOR_FIX
        }
        stateFlow.value = when {
            !grantedFinePermission -> stateFlow.value.copy(failure = RecordingFailure.LocationDenied)
            refusesNextResume -> stateFlow.value.copy(failure = RecordingFailure.ResumeRefused)
            else -> stateFlow.value.copy(
                phase = resumedPhase,
                isAutoPaused = false,
                recoveryState = RecordingRecoveryState.Absent,
                failure = null,
                isLocationConfirmed = true,
                hasRun = true
            )
        }
        if (stateFlow.value.failure == null) nameTypedAtFailedStop = null
        refusesNextResume = false
    }

    override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? {
        settledStopGate?.await()
        val current = stateFlow.value
        val sessionId = current.sessionId
        val matchesExpected = expectedSessionId == null || sessionId == expectedSessionId
        if (!current.isStoppable || sessionId == null || !matchesExpected) return null
        val step = nextStopStepOverride ?: RecordingStopStep.resolve(
            hasDrawableLeg = RecordingPreparation.hasDrawableRouteLeg(traceFlow.value.points),
            holdsKeepsakes = holdsKeepsakesForStop
        )
        return SettledRecordingStop(sessionId = sessionId, step = step, typedName = nameTypedAtFailedStop)
    }

    override suspend fun suggestedTitleForSession(expectedSessionId: String): String? {
        val current = stateFlow.value
        return if (!current.isStoppable || current.sessionId != expectedSessionId) {
            null
        } else {
            RecordingTitle.defaultTitle(
                current.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
                EnglishRecordingTitleWords
            )
        }
    }

    override suspend fun stop(customName: String?, offeredTitle: String?, expectedSessionId: String?): Result<Hike> {
        val targetScope = externalScope
        return if (targetScope != null) {
            targetScope.async { executeStop(customName, offeredTitle, expectedSessionId) }.await()
        } else {
            executeStop(customName, offeredTitle, expectedSessionId)
        }
    }

    override suspend fun stopAgain(expectedSessionId: String): Result<Hike> {
        val current = stateFlow.value
        val failedStop = (current.failure as? RecordingFailure.Storage)?.failedStop
        return if (failedStop == null || current.sessionId != expectedSessionId) {
            Result.failure(IllegalStateException("No failed stop to do again."))
        } else {
            stateFlow.value = current.copy(phase = RecordingPhase.PAUSED, failure = null)
            stop(failedStop.customName, failedStop.offeredTitle, expectedSessionId)
        }
    }

    private suspend fun executeStop(
        customName: String?,
        offeredTitle: String?,
        expectedSessionId: String?
    ): Result<Hike> {
        preStopGate?.await()
        val current = stateFlow.value
        val matchesExpected = expectedSessionId == null || current.sessionId == expectedSessionId
        val canStop = current.isStoppable &&
            current.sessionId != null &&
            current.sessionStartedAtEpochMillis != null &&
            matchesExpected
        if (!canStop) {
            return Result.failure(IllegalStateException("No matching active recording is ready to stop."))
        }
        stopCount += 1
        lastCustomName = customName
        lastOfferedTitle = offeredTitle
        stateFlow.value = current.copy(
            phase = RecordingPhase.SAVING,
            isAutoPaused = false,
            isLocationOff = false,
            failure = null
        )
        stopGate?.await()
        return when {
            failsNextStopWrite -> {
                failsNextStopWrite = false
                nameTypedAtFailedStop = RecordingStopName.typed(customName.orEmpty(), offeredTitle)
                val failedStop = FailedRecordingStop(customName, offeredTitle, defaultStartEpochMillis)
                fail(RecordingFailure.Storage("Stop failed", failedStop = failedStop))
                Result.failure(IllegalStateException("Stop failed"))
            }
            // The recording stays, for the hiker to go on with or discard.
            !RecordingPreparation.hasDrawableRouteLeg(traceFlow.value.points) -> {
                fail(RecordingFailure.TooShort)
                Result.failure(IllegalStateException("Recording has fewer than two points."))
            }
            else -> save(customName, offeredTitle)
        }
    }

    private suspend fun save(customName: String?, offeredTitle: String?): Result<Hike> {
        val injectedError = nextStopFailure?.also { nextStopFailure = null }
        return when {
            injectedError != null -> {
                fail(RecordingFailure.Save(injectedError.message ?: "Save failed"), canRetrySave = true)
                Result.failure(injectedError)
            }
            keepsStopsUnsaved -> keepUnsaved(customName, offeredTitle)
            else -> finishWithHike(customName, offeredTitle)
        }
    }

    /** The name the hiker typed, unless it is the one offered, or `null`; as the real Stop reads it. */
    private fun typedName(customName: String?, offeredTitle: String?): String? =
        RecordedHike.boundedCustomName(RecordingStopName.typed(customName.orEmpty(), offeredTitle))

    private fun resolvedTitle(offeredTitle: String?): String = RecordedHike.boundedTitle(
        offeredTitle?.takeIf(String::isNotBlank) ?: stateFlow.value.draftTitle ?: RecordingTitle.defaultTitle(
            stateFlow.value.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
            EnglishRecordingTitleWords
        )
    )

    private fun keepUnsaved(customName: String?, offeredTitle: String?): Result<Hike> {
        val current = stateFlow.value
        val sessionId = checkNotNull(current.sessionId) { "Only a session is kept" }
        val summary = KeptRecordingSummary(
            name = typedName(customName, offeredTitle) ?: resolvedTitle(offeredTitle),
            startedAtEpochMillis = current.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
            distanceMeters = statsFlow.value.distanceMeters,
            recordedSeconds = statsFlow.value.recordedDurationSeconds
        )
        stateFlow.value = current.copy(libraryUnavailable = true, keptRecording = KeptRecording(sessionId, summary))
        resetState()
        return Result.failure(RecordingKeptException(sessionId))
    }

    /** A GPX file named after the kept hike, as the real engine builds one from its journal. */
    override suspend fun exportKeptRecording(): Result<ExportedGpx> {
        keptExportCount += 1
        val failure = nextKeptExportFailure
        nextKeptExportFailure = null
        val current = stateFlow.value
        val summary = current.keptRecording?.summary?.takeIf { current.phase == RecordingPhase.IDLE }
        return when {
            failure != null -> Result.failure(failure)
            summary == null -> Result.failure(IllegalStateException("No kept recording to share"))
            else -> Result.success(
                ExportedGpx(
                    fileName = "${summary.name}.gpx",
                    xml = "<gpx><trk><name>${summary.name}</name></trk></gpx>"
                )
            )
        }
    }

    override suspend fun discardKeptRecording(expectedSessionId: String?): Boolean {
        keptDiscardCount += 1
        val current = stateFlow.value
        val kept = current.keptRecording
        val matches = kept != null && kept.sessionId == expectedSessionId && current.phase == RecordingPhase.IDLE
        val discards = matches && !failsNextKeptDiscard
        if (matches) failsNextKeptDiscard = false
        if (discards) {
            stateFlow.value = current.copy(keptRecording = null)
            resetState()
        }
        return discards
    }

    override suspend fun retrySave(): Result<Hike> {
        val targetScope = externalScope
        return if (targetScope != null) {
            targetScope.async { executeRetrySave() }.await()
        } else {
            executeRetrySave()
        }
    }

    private suspend fun executeRetrySave(): Result<Hike> {
        retrySaveCount += 1
        if (!stateFlow.value.canRetrySave) {
            return Result.failure(IllegalStateException("No failed recording save is ready to retry."))
        }
        stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.SAVING, failure = null)
        stopGate?.await()
        return save(lastCustomName, lastOfferedTitle)
    }

    override suspend fun discard() {
        discardCount += 1
        val injectedError = nextDiscardFailure
        if (injectedError != null) {
            nextDiscardFailure = null
            // A save that waited to be tried again is no longer wanted.
            fail(RecordingFailure.Discard(injectedError.message ?: "Discard failed"))
            return
        }
        resetState(preserveCompletedSave = false)
    }

    override suspend fun discardSession(expectedSessionId: String): Boolean {
        discardGate?.await()
        return if (stateFlow.value.sessionId != expectedSessionId) {
            false
        } else {
            discard()
            stateFlow.value.phase == RecordingPhase.IDLE
        }
    }

    override suspend fun discardSessionIfEmpty(expectedSessionId: String): EmptySessionDiscardResult {
        discardGate?.await()
        val decision = settledStopDecision(expectedSessionId)
        return when {
            decision == null -> EmptySessionDiscardResult.StaleOrBusy
            decision.step != RecordingStopStep.END_EMPTY -> EmptySessionDiscardResult.NotEmpty(decision.step)
            else -> {
                discard()
                if (stateFlow.value.phase == RecordingPhase.IDLE) {
                    EmptySessionDiscardResult.Discarded
                } else {
                    EmptySessionDiscardResult.CleanupFailed
                }
            }
        }
    }

    override fun dismissFailure() {
        val current = stateFlow.value
        if ((current.phase != RecordingPhase.FAILED && !current.isResumeRefused) || current.canRetrySave) return
        if (current.failure is RecordingFailure.Discard && current.sessionId != null) return
        if (current.sessionId == null) {
            resetState()
        } else {
            stateFlow.value = current.copy(phase = RecordingPhase.PAUSED, failure = null)
        }
    }

    override fun dismissRecoveryNotice() {
        val current = stateFlow.value
        if (current.recoveryState == RecordingRecoveryState.Resumed) {
            stateFlow.value = current.copy(recoveryState = RecordingRecoveryState.Absent)
        }
    }

    override suspend fun recoverOpenSession(automaticallyResume: Boolean) {
        recoverCount += 1
        val current = stateFlow.value
        if (current.phase == RecordingPhase.IDLE && current.sessionId == null) {
            recoverGate?.let { gate ->
                stateFlow.value = current.copy(phase = RecordingPhase.RECOVERING)
                gate.await()
            }
            val recovered = sessionRecoveredAtLaunch
            stateFlow.value = recovered?.copy(recoverySettled = true) ?: current.copy(recoverySettled = true)
        }
    }

    override suspend fun flushJournal() {
        flushCount += 1
    }

    fun emitStats(snapshot: RecordingStatsSnapshot) {
        statsFlow.value = snapshot
        if (snapshot.pointCount > 0 && stateFlow.value.phase == RecordingPhase.WAITING_FOR_FIX) {
            stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.RECORDING)
        }
    }

    /** The line so far: what a Stop saves, and what makes a recording more than a wait for a fix. */
    fun emitTrace(snapshot: RecordingTraceSnapshot) {
        traceFlow.value = snapshot
        if (snapshot.pointCount > 0 && stateFlow.value.phase == RecordingPhase.WAITING_FOR_FIX) {
            stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.RECORDING)
        }
    }

    fun setSessionState(state: RecordingSessionState) {
        stateFlow.value = state
    }

    fun simulateFailure(failure: RecordingFailure, canRetrySave: Boolean = false) = fail(failure, canRetrySave)

    private suspend fun finishWithHike(customName: String?, offeredTitle: String?): Result<Hike> {
        val current = stateFlow.value
        val sessionId = checkNotNull(current.sessionId) { "Only a session is saved" }
        val hikeId = HikeId(sessionId)
        val saved = Hike(
            id = hikeId,
            title = resolvedTitle(offeredTitle),
            customName = typedName(customName, offeredTitle),
            distanceMeters = statsFlow.value.distanceMeters,
            durationSeconds = statsFlow.value.recordedDurationSeconds,
            dateEpochMillis = current.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
            tintHex = RouteTint.DEFAULT_HEX,
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = RouteLinePattern.Default,
            routeBorderHex = RouteBorder.NONE_HEX,
            route = traceFlow.value.points
        )
        completedSaveFlow.value = CompletedRecordingSave(sessionId = sessionId, hikeId = hikeId, generation = null)
        resetState(preserveCompletedSave = true)
        savedAnswerGate?.await()
        return Result.success(saved)
    }

    /** Forgets the session; what the launch found out about the library and its journal stays known. */
    private fun resetState(preserveCompletedSave: Boolean = false) {
        if (!preserveCompletedSave) {
            completedSaveFlow.value = null
        }
        nameTypedAtFailedStop = null
        val current = stateFlow.value
        stateFlow.value = RecordingSessionState(
            libraryUnavailable = current.libraryUnavailable,
            keptRecording = current.keptRecording,
            recoverySettled = current.recoverySettled
        )
        statsFlow.value = RecordingStatsSnapshot()
        traceFlow.value = RecordingTraceSnapshot()
    }

    companion object {
        const val DEFAULT_SUGGESTED_EPOCH_MILLIS = 1_781_510_400_000L // 2026-06-15T08:00:00Z
    }
}
