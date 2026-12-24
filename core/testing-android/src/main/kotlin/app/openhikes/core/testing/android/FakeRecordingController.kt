package app.openhikes.core.testing.android

import app.openhikes.core.common.RecordingStopName
import app.openhikes.core.common.RecordingTitle
import app.openhikes.core.location.CompletedRecordingSave
import app.openhikes.core.location.KeptRecording
import app.openhikes.core.location.KeptRecordingSummary
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingKeptException
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.ExportedGpx
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeSummary
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPreparation
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingRecoverySummary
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
    var simulatedElapsedSeconds: Double = 0.0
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

    private var sessionCounter = 1

    override fun elapsedSeconds(): Double = simulatedElapsedSeconds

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

    override suspend fun start(carrying: RecordingSeed?) {
        startCount += 1
        startSeeds += carrying
        // The journal holds the kept recording, which a new one would replace.
        if (stateFlow.value.keptRecording != null) return
        unclaimedSeed = null
        completedSaveFlow.value = null
        if (!grantedFinePermission) {
            unclaimedSeed = carrying
            stateFlow.value = stateFlow.value.copy(
                phase = RecordingPhase.FAILED,
                failure = RecordingFailure.LocationDenied
            )
            return
        }
        val sessionId = "fake-recording-${sessionCounter++}"
        stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.WAITING_FOR_FIX,
            sessionId = sessionId,
            sessionStartedAtEpochMillis = defaultStartEpochMillis,
            draftTitle = RecordingTitle.defaultTitle(defaultStartEpochMillis, EnglishRecordingTitleWords),
            libraryUnavailable = keepsStopsUnsaved,
            recoverySettled = true,
            isLocationConfirmed = true
        )
        traceFlow.value = traceFlow.value.copy(hikeId = HikeId(sessionId))
    }

    override suspend fun onPermissionResult(grantedFine: Boolean) = onPermissionResult(grantedFine, carrying = null)

    override suspend fun onPermissionResult(grantedFine: Boolean, carrying: RecordingSeed?) {
        grantedFinePermission = grantedFine
        if (grantedFine) {
            start(carrying)
        } else {
            unclaimedSeed = carrying
            stateFlow.value = stateFlow.value.copy(
                phase = RecordingPhase.FAILED,
                failure = RecordingFailure.LocationDenied
            )
        }
    }

    override suspend fun pause(expectedSessionId: String?) {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return
        pauseCount += 1
        if (!stateFlow.value.isActive) return
        stateFlow.value = stateFlow.value.copy(
            phase = RecordingPhase.PAUSED,
            isAutoPaused = false
        )
    }

    override suspend fun resume(expectedSessionId: String?): RecordingFailure? {
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) return null
        resumeCount += 1
        if (stateFlow.value.isActive) goOnUnlessRefused()
        return stateFlow.value.failure
    }

    private fun goOnUnlessRefused() {
        val resumedPhase = if (statsFlow.value.pointCount > 0) {
            RecordingPhase.RECORDING
        } else {
            RecordingPhase.WAITING_FOR_FIX
        }
        stateFlow.value = if (refusesNextResume) {
            stateFlow.value.copy(failure = RecordingFailure.ResumeRefused)
        } else {
            stateFlow.value.copy(
                phase = resumedPhase,
                isAutoPaused = false,
                recoveryState = RecordingRecoveryState.Absent,
                failure = null,
                isLocationConfirmed = true
            )
        }
        refusesNextResume = false
    }

    override suspend fun settledStopDecision(expectedSessionId: String?): SettledRecordingStop? {
        settledStopGate?.await()
        val current = stateFlow.value
        val sessionId = current.sessionId
        val matchesExpected = expectedSessionId == null || sessionId == expectedSessionId
        if (!current.isStoppable || sessionId == null || !matchesExpected) return null
        val points = traceFlow.value.points
        val hasDrawableLeg = if (points.isNotEmpty()) {
            RecordingPreparation.hasDrawableRouteLeg(points)
        } else {
            statsFlow.value.pointCount >= MINIMUM_SAVE_POINTS
        }
        val step = nextStopStepOverride ?: RecordingStopStep.resolve(
            hasDrawableLeg = hasDrawableLeg,
            holdsKeepsakes = holdsKeepsakesForStop
        )
        return SettledRecordingStop(sessionId = sessionId, step = step)
    }

    override suspend fun suggestedTitle(): String = RecordingTitle.defaultTitle(
        stateFlow.value.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
        EnglishRecordingTitleWords
    )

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

    private suspend fun executeStop(
        customName: String?,
        offeredTitle: String?,
        expectedSessionId: String?
    ): Result<Hike> {
        preStopGate?.await()
        if (expectedSessionId != null && stateFlow.value.sessionId != expectedSessionId) {
            return Result.failure(IllegalStateException("Recording session changed before stop."))
        }
        stopCount += 1
        lastCustomName = customName
        lastOfferedTitle = offeredTitle
        stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.SAVING, isAutoPaused = false)
        stopGate?.await()
        val points = traceFlow.value.points
        val hasDrawableLeg = if (points.isNotEmpty()) {
            RecordingPreparation.hasDrawableRouteLeg(points)
        } else {
            points.size >= MINIMUM_SAVE_POINTS
        }
        val injectedError = nextStopFailure
        return when {
            !hasDrawableLeg -> {
                discard()
                Result.failure(
                    IllegalStateException("Recording discarded with fewer than $MINIMUM_SAVE_POINTS points")
                )
            }
            injectedError != null -> {
                nextStopFailure = null
                stateFlow.value = stateFlow.value.copy(
                    phase = RecordingPhase.FAILED,
                    failure = RecordingFailure.Save(injectedError.message ?: "Save failed"),
                    canRetrySave = true
                )
                Result.failure(injectedError)
            }
            keepsStopsUnsaved -> keepUnsaved(customName, offeredTitle)
            else -> finishWithHike(customName, offeredTitle)
        }
    }

    private suspend fun keepUnsaved(customName: String?, offeredTitle: String?): Result<Hike> {
        val current = stateFlow.value
        val sessionId = current.sessionId ?: "fake-hike"
        val summary = KeptRecordingSummary(
            name = customName?.takeIf(String::isNotBlank) ?: offeredTitle ?: current.draftTitle ?: suggestedTitle(),
            startedAtEpochMillis = current.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
            distanceMeters = statsFlow.value.distanceMeters,
            recordedSeconds = maxOf(simulatedElapsedSeconds, statsFlow.value.recordedDurationSeconds)
        )
        resetState()
        stateFlow.value = RecordingSessionState(
            libraryUnavailable = true,
            keptRecording = KeptRecording(sessionId, summary)
        )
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
        if (discards) stateFlow.value = current.copy(keptRecording = null)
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
        stateFlow.value = stateFlow.value.copy(phase = RecordingPhase.SAVING, failure = null)
        stopGate?.await()
        val injectedError = nextStopFailure
        if (injectedError != null) {
            nextStopFailure = null
            stateFlow.value = stateFlow.value.copy(
                phase = RecordingPhase.FAILED,
                failure = RecordingFailure.Save(injectedError.message ?: "Save failed"),
                canRetrySave = true
            )
            return Result.failure(injectedError)
        }
        return finishWithHike(lastCustomName, lastOfferedTitle)
    }

    override suspend fun discard() {
        discardCount += 1
        val injectedError = nextDiscardFailure
        if (injectedError != null) {
            nextDiscardFailure = null
            stateFlow.value = stateFlow.value.copy(
                phase = RecordingPhase.FAILED,
                isAutoPaused = false,
                failure = RecordingFailure.Discard(injectedError.message ?: "Discard failed")
            )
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

    fun emitTrace(snapshot: RecordingTraceSnapshot) {
        traceFlow.value = snapshot
    }

    fun setSessionState(state: RecordingSessionState) {
        stateFlow.value = state
    }

    fun simulateAutoPause() {
        val current = stateFlow.value
        if (!current.isActive) return
        stateFlow.value = current.copy(phase = RecordingPhase.PAUSED, isAutoPaused = true)
    }

    fun simulateRecoveryDecision(summary: RecordingRecoverySummary) {
        val sessionId = stateFlow.value.sessionId ?: "recovered-session"
        stateFlow.value = RecordingSessionState(
            phase = RecordingPhase.PAUSED,
            sessionId = sessionId,
            sessionStartedAtEpochMillis = summary.startedAtEpochMillis,
            recoveryState = RecordingRecoveryState.NeedsDecision(summary),
            draftTitle = RecordingTitle.defaultTitle(summary.startedAtEpochMillis, EnglishRecordingTitleWords)
        )
    }

    fun simulateFailure(failure: RecordingFailure, canRetrySave: Boolean = false) {
        stateFlow.value = stateFlow.value.copy(
            phase = RecordingPhase.FAILED,
            failure = failure,
            canRetrySave = canRetrySave
        )
    }

    fun advanceElapsedSeconds(deltaSeconds: Double) {
        simulatedElapsedSeconds += deltaSeconds
    }

    private suspend fun finishWithHike(customName: String?, offeredTitle: String?): Result<Hike> {
        val current = stateFlow.value
        val resolvedTitle = offeredTitle ?: current.draftTitle ?: suggestedTitle()
        val resolvedCustomName = customName?.let {
            if (offeredTitle != null) RecordingStopName.typed(it, offeredTitle) else it.takeIf(String::isNotBlank)
        }
        val sessionId = current.sessionId ?: "fake-hike"
        val hikeId = HikeId(sessionId)
        val saved = Hike(
            id = hikeId,
            title = resolvedTitle,
            customName = resolvedCustomName,
            distanceMeters = statsFlow.value.distanceMeters,
            durationSeconds = maxOf(simulatedElapsedSeconds, statsFlow.value.recordedDurationSeconds),
            dateEpochMillis = current.sessionStartedAtEpochMillis ?: defaultStartEpochMillis,
            tintHex = RouteTint.DEFAULT_HEX,
            routeWidthDp = HikeSummary.DEFAULT_ROUTE_WIDTH_DP,
            linePattern = RouteLinePattern.Default,
            routeBorderHex = RouteBorder.NONE_HEX,
            route = traceFlow.value.points
        )
        completedSaveFlow.value = CompletedRecordingSave(sessionId = sessionId, hikeId = hikeId)
        resetState(preserveCompletedSave = true)
        savedAnswerGate?.await()
        return Result.success(saved)
    }

    private fun resetState(preserveCompletedSave: Boolean = false) {
        simulatedElapsedSeconds = 0.0
        if (!preserveCompletedSave) {
            completedSaveFlow.value = null
        }
        stateFlow.value = RecordingSessionState()
        statsFlow.value = RecordingStatsSnapshot()
        traceFlow.value = RecordingTraceSnapshot()
    }

    companion object {
        const val DEFAULT_SUGGESTED_EPOCH_MILLIS = 1_781_510_400_000L // 2026-06-15T08:00:00Z
        private const val MINIMUM_SAVE_POINTS = 2
    }
}
