package app.openhikes.core.location

import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.EmptySessionDiscardResult
import app.openhikes.core.model.ExportedGpx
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
    /**
     * The recording waits because Location is switched off on the phone: a [RecordingPhase.PAUSED]
     * the hiker did not ask for, which the engine ends by itself once Location is back on.
     */
    val isLocationOff: Boolean = false,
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
    /** A hike waiting unsaved in the journal, which no new recording may replace. */
    val keptRecording: KeptRecording? = null,
    /**
     * Whether this process has settled cold-start journal recovery (or started a session), so
     * [RecordingPhase.IDLE] is authoritative rather than an unverified initial state.
     */
    val recoverySettled: Boolean = false,
    /**
     * Whether Android took the request for fixes since the recording last started or went on. A
     * capturing [phase] is published a moment earlier, while the start can still be refused.
     */
    val isLocationConfirmed: Boolean = false,
    /**
     * Whether this recording ever ran: it had the service and location at least once, or was brought
     * back from the journal, still under way, with points in it. It stays so while paused, failed or
     * being saved. One that never ran may still come to nothing, even once its failure is dismissed
     * and it reads paused.
     */
    val hasRun: Boolean = false,
    /**
     * Tells a start that failed before it had a session from the next one: that may fail in the same
     * way before anyone saw that there was a next ([isStartLost]).
     */
    val failedStartId: Int? = null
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

    /**
     * Whether there is a recording to show the hiker. Unlike [isActive] not yet while a launch only
     * looks for one the last left unfinished, which every launch does: until it finds one, a screen
     * that shows a recording under way would show it for a moment and take it back.
     */
    val holdsRecording: Boolean
        get() = isActive && sessionId != null

    val isCapturingFixes: Boolean
        get() = isActive && phase.isCapturingFixes

    /**
     * A Start came to nothing: there is no recording, and only this says so until the hiker dismisses
     * it ([RecordingController.dismissFailure]) or starts again. Not one that ended on a location
     * question: that no was the hiker's own, given where they were asked.
     */
    val isStartLost: Boolean
        get() = phase == RecordingPhase.FAILED &&
            sessionId == null &&
            failure != RecordingFailure.LocationDenied &&
            failure != RecordingFailure.PreciseLocationRequired

    /** Capturing, with the service and location behind it: no longer a start that may yet fail. */
    val isRunning: Boolean
        get() = isCapturingFixes && isLocationConfirmed

    /** A delayed Retry Save may only open the failed recording the hiker saw. */
    fun needsSaveRetry(expectedSessionId: String): Boolean =
        phase == RecordingPhase.FAILED && canRetrySave && sessionId == expectedSessionId

    val isStoppable: Boolean
        get() = isActive && phase.isStoppable

    /**
     * The phase its controls act on. A recording waiting for Location goes on by itself, so what
     * the hiker can ask of it is to pause or stop, as of one that is running.
     */
    val controlPhase: RecordingPhase
        get() = if (isLocationOff) RecordingPhase.RECORDING else phase

    /** A Resume could not go through: the recording stays paused as it was, and [failure] says why. */
    val isResumeRefused: Boolean
        get() = phase == RecordingPhase.PAUSED && failure != null

    /** This session in [next], with no pause of the engine's own under way and no failure to tell of. */
    internal fun movedTo(next: RecordingPhase): RecordingSessionState =
        copy(phase = next, isAutoPaused = false, isLocationOff = false, failure = null)
}

/**
 * App-scoped completion token published when a recording save finishes into [hikeId], surviving
 * temporary navigation away from the recording screen.
 */
data class CompletedRecordingSave(val sessionId: String, val hikeId: HikeId, val generation: Long?)

/**
 * A hike that waits in the recording journal, unsaved, and which nothing but its save or the
 * hiker's own Discard may replace or delete: no new recording starts while it waits.
 *
 * It waits for one of two things ([waitsFor]). A recording stopped on a launch that could not open
 * the hike library waits for the first launch that can, which saves it before anything else can
 * start a recording ([KeptRecordingWait.LIBRARY]). A journal the save could not take on a launch
 * whose library did open (a write that failed, a full phone, a journal that could not be read)
 * waits for the save to be tried again: at each launch, at each attempt to start a recording,
 * and when the hiker asks ([KeptRecordingWait.SAVE_RETRY]).
 *
 * [sessionId] and [summary] are `null` for a journal that could not be read.
 */
data class KeptRecording(
    val sessionId: String?,
    val summary: KeptRecordingSummary? = null,
    val waitsFor: KeptRecordingWait = KeptRecordingWait.LIBRARY
)

/** What the kept hike's card shows of it, read from its journal. */
data class KeptRecordingSummary(
    /** The name it will be saved under: the one the hiker typed, else the one the Stop resolved. */
    val name: String,
    val startedAtEpochMillis: Long,
    val distanceMeters: Double,
    /** The time recorded, pauses left out, or `null` for a recording too short to time. */
    val recordedSeconds: Double?,
    /** Whether the journal contains a complete copy of the places, which may be empty. */
    val placesAvailable: Boolean = false
)

/** What a [KeptRecording] waits for; see there. */
enum class KeptRecordingWait {
    LIBRARY,
    SAVE_RETRY
}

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

    /**
     * Whether a start asked for has yet to come to anything: [state] still reads idle until its
     * recording is published or has failed, which may be long after the screen that asked closed.
     *
     * It is up before the start is under way and goes down only once [state] says what came of it,
     * so whoever asks whether a recording comes first reads this first and [state] after. What may
     * begin beside one is [OutingOwner]'s to say.
     */
    val isStartPending: Boolean
        get() = false

    suspend fun start()

    /**
     * Starts a recording that begins with [carrying], the ground a walk handed over covered, or an
     * ordinary one for `null`. Either lets go of [unclaimedSeed]: a seed is one start's.
     *
     * Returns once it runs or has failed ([RecordingSessionState.failure]). A caller cancelled
     * meanwhile, as when its screen closes, cancels only its own wait: the start is carried through.
     */
    suspend fun start(carrying: RecordingSeed?) {
        start()
    }

    suspend fun onPermissionResult(grantedFine: Boolean)

    /**
     * [onPermissionResult] for a start asked for with [carrying], which the start it lets through
     * begins with, and which a refusal keeps as [unclaimedSeed] for the recording screen's retry.
     * Carried through like [start] when the caller is cancelled meanwhile.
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

    /**
     * Goes on from a pause, and answers what kept this very Resume from it: `null` when the recording
     * goes on or waits for Location, and when [expectedSessionId] is no longer the recording. When
     * Android will not let the location service run, the recording stays paused
     * ([RecordingFailure.ResumeRefused]), and its [RecordingSessionState.failure] says so.
     */
    suspend fun resume(expectedSessionId: String? = null): RecordingFailure?

    suspend fun settledStopDecision(expectedSessionId: String? = null): SettledRecordingStop?

    suspend fun suggestedTitleForSession(expectedSessionId: String): String?

    /**
     * Ends the recording and saves it. When an earlier Stop could not be written and the recording has
     * not gone on since, the hike ended at that one, and is saved under its name unless this Stop
     * brings one, as the tile's and the watch's do not.
     */
    suspend fun stop(
        customName: String? = null,
        offeredTitle: String? = null,
        expectedSessionId: String? = null
    ): Result<Hike>

    /**
     * Does the Stop of [expectedSessionId] that could not be written ([RecordingFailure.Storage.failedStop])
     * again: under the name it was given, and with the hike ending when that Stop was asked for, however
     * long ago. Fails without changing anything when no such Stop waits any longer.
     */
    suspend fun stopAgain(expectedSessionId: String): Result<Hike> =
        Result.failure(IllegalStateException("No failed stop to do again."))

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
     * The recording an earlier process left under way or paused, as long as this one has not brought
     * it back: read from the journal and left as it is, so that a button about one hike can tell
     * first whose recording [recoverOpenSession] would bring back.
     */
    suspend fun unrecoveredSessionId(): String? = null

    /**
     * The kept hike’s track and available places ([RecordingSessionState.keptRecording]) as GPX,
     * built from its journal without the library. Fails when no readable hike is kept or nothing is
     * idle. Changes nothing: sharing a kept hike does not discard it.
     */
    suspend fun exportKeptRecording(): Result<ExportedGpx> = Result.failure(IllegalStateException("No kept recording"))

    /**
     * Deletes the kept hike [expectedSessionId] (`null` for one that could not be read) from this
     * device, as the hiker asked, and lets recording start again. `true` once it is gone; `false`
     * when that hike is no longer the one kept, or when its journal could not be deleted, which
     * keeps it as it was.
     */
    suspend fun discardKeptRecording(expectedSessionId: String?): Boolean = false

    /**
     * Whether a recording is under way, or was cut off with the process and still waits to be
     * recovered: a process started in the background has not recovered it yet, and reading the
     * journal is how it can tell, without recovering it there.
     */
    suspend fun hasUnsettledRecording(): Boolean = state.value.isActive

    suspend fun flushJournal()
}
