package app.openhikes.core.location

import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingRecoveryState
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RecordingStatsSnapshot
import app.openhikes.core.model.RecordingStopStep
import app.openhikes.core.model.RecordingTraceSnapshot
import app.openhikes.core.model.SettledRecordingStop
import kotlinx.coroutines.flow.StateFlow

/**
 * Coarse UI/lifecycle state for live trail recording, kept separate from high-frequency
 * per-fix [RecordingStatsSnapshot] and [RecordingTraceSnapshot] streams.
 */
data class RecordingSessionState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val sessionId: String? = null,
    val sessionStartedAtEpochMillis: Long? = null,
    val isAutoPaused: Boolean = false,
    val energyProfile: RecordingEnergyProfile = RecordingEnergyProfile.Precise,
    val recoveryState: RecordingRecoveryState = RecordingRecoveryState.Absent,
    val failure: RecordingFailure? = null,
    val canRetrySave: Boolean = false,
    val draftTitle: String? = null,
    /**
     * The last phase change the engine wrote that the phone should feel, numbered as it was
     * written so a collector that missed the states in between still reads the right one; see
     * [RecordingStateFlow].
     */
    val hapticCue: ActivityHapticCue? = null,
    /**
     * This launch could not open the hike library: a recording is carried by its journal alone,
     * and Stop keeps it there ([keptRecording]) for a later launch to save. A photo or place has
     * no hike to go into until then, so none is offered. See [DefaultRecordingController].
     */
    val libraryUnavailable: Boolean = false,
    /** A stopped recording this launch keeps unsaved, and which no new recording may replace. */
    val keptRecording: KeptRecording? = null
) {
    val isActive: Boolean
        get() = when (phase) {
            RecordingPhase.IDLE -> false
            RecordingPhase.RECOVERING -> true
            RecordingPhase.WAITING_FOR_FIX,
            RecordingPhase.RECORDING,
            RecordingPhase.PAUSED,
            RecordingPhase.SAVING,
            RecordingPhase.FAILED -> sessionId != null
        }

    val isCapturingFixes: Boolean
        get() = isActive && phase.isCapturingFixes

    val isStoppable: Boolean
        get() = isActive && phase.isStoppable
}

/**
 * App-scoped completion token published when a recording save finishes into [hikeId], surviving
 * temporary navigation away from the recording screen.
 */
data class CompletedRecordingSave(val sessionId: String, val hikeId: HikeId)

/**
 * A stopped recording kept in its journal, with its points, pauses, end and name, because this
 * launch could not open the hike library to save it. The first launch that can open the library
 * saves it as the hike [sessionId], before anything else can start a recording. Until then no new
 * recording starts: the journal holds one recording, and a new one would replace it.
 */
data class KeptRecording(val sessionId: String)

/**
 * What [RecordingController.stop] answers when the recording was kept rather than saved
 * ([KeptRecording]): there is no hike yet to open, to show as saved, or to ask a rating after.
 */
class RecordingKeptException(val sessionId: String) :
    IllegalStateException("The hike library could not be opened; the recording is kept to be saved later.")

/**
 * App-scoped live recording engine contract shared between `:feature:recording`, `:app`,
 * and [RecordingForegroundService].
 */
@Suppress("TooManyFunctions")
interface RecordingController {
    val state: StateFlow<RecordingSessionState>
    val stats: StateFlow<RecordingStatsSnapshot>
    val trace: StateFlow<RecordingTraceSnapshot>
    val completedSave: StateFlow<CompletedRecordingSave?>

    fun elapsedSeconds(): Double

    fun photoCoordinateAt(shutterEpochMillis: Long?): GeoCoordinate?

    fun consumeCompletedSave(hikeId: HikeId)

    suspend fun start()

    /**
     * Starts a recording that begins with [carrying], the ground a walk handed over covered, or an
     * ordinary one for `null`. Either lets go of [unclaimedSeed]: a seed is one start's.
     */
    suspend fun start(carrying: RecordingSeed?) {
        start()
    }

    suspend fun onPermissionResult(grantedFine: Boolean)

    /**
     * [onPermissionResult] for a start asked for with [carrying], which the start it lets through
     * begins with, and which a refusal keeps as [unclaimedSeed] for the recording screen's retry.
     */
    suspend fun onPermissionResult(grantedFine: Boolean, carrying: RecordingSeed?) {
        onPermissionResult(grantedFine)
    }

    /**
     * What a *Record Instead* whose start failed before any session took it (location refused, a
     * journal or draft that would not open) carried. The walk had already ended, so the recording
     * screen's Start and Try Again start with it again rather than lose the ground walked. Held in
     * memory only, and only while that screen is open: a relaunch or a later visit starts nothing
     * with it.
     */
    val unclaimedSeed: RecordingSeed?
        get() = null

    /**
     * Lets go of [unclaimedSeed]: a walk has started, so a recording clocked from the old one's
     * start would overlap it, or the recording screen that offered the retry has closed.
     */
    fun letGoOfUnclaimedWalk() = Unit

    suspend fun pause(expectedSessionId: String? = null)

    suspend fun resume(expectedSessionId: String? = null)

    suspend fun settledStopStep(): RecordingStopStep? = settledStopDecision()?.step

    suspend fun settledStopDecision(expectedSessionId: String? = null): SettledRecordingStop?

    suspend fun suggestedTitle(): String

    suspend fun suggestedTitleForSession(expectedSessionId: String): String?

    suspend fun stop(
        customName: String? = null,
        offeredTitle: String? = null,
        expectedSessionId: String? = null
    ): Result<Hike>

    suspend fun retrySave(): Result<Hike>

    suspend fun discard()

    /**
     * Discards [expectedSessionId] and returns `true` only once its journal and draft are both gone.
     * A failed cleanup keeps the session as [RecordingFailure.Discard], and calling this again
     * finishes it.
     */
    suspend fun discardSession(expectedSessionId: String): Boolean

    /**
     * Atomically verifies under the recording engine lock that [expectedSessionId] still qualifies
     * for [RecordingStopStep.END_EMPTY] before discarding it, returning [EmptySessionDiscardResult]
     * so callers can route to saving or confirmation if a fix or keepsake arrived in the meantime.
     */
    suspend fun discardSessionIfEmpty(expectedSessionId: String): EmptySessionDiscardResult

    fun dismissFailure()

    fun dismissRecoveryNotice()

    suspend fun recoverOpenSession(automaticallyResume: Boolean = true)

    /**
     * Whether a recording is under way, or was cut off with the process and still waits to be
     * recovered: a process started in the background has not recovered it yet, and reading the
     * journal is how it can tell, without recovering it there.
     */
    suspend fun hasUnsettledRecording(): Boolean = state.value.isActive

    suspend fun flushJournal()
}
