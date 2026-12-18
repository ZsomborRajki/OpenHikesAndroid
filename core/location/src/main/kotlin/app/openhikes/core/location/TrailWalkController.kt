package app.openhikes.core.location

import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.AskedWalkKey
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeWalk
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionSpeechStatus
import app.openhikes.core.model.RecordingSeed
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailJunctionCoverage
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.WalkTimeLeftMark
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Announcement shown over the map when an automatic walk begins from movement along a trail.
 */
data class TrailWalkStartNotice(val hikeId: HikeId, val title: String)

/**
 * The trail whose screen the hiker opened last, as *Background Trail Tracking* arms it. [visit]
 * grows each time a trail's screen opens afresh, so an open screen whose hike merely changed can be
 * told apart from the hiker opening it again.
 */
data class OpenedTrail(val hike: Hike, val visit: Long)

/** What a walk asked for by an arrival at the armed trail, with OpenHikes closed, came to. */
enum class TrailArrivalStart {
    /** Following, in the location foreground service. */
    STARTED,

    /** Nothing started: a walk or recording already under way, the trail gone, or its checkpoint unsaved. */
    NOT_STARTED,

    /** Android refused the foreground service, so the walk could not follow the hiker. */
    SERVICE_REFUSED
}

/**
 * Prompt raised once per committed off-trail departure while actively following a hike.
 */
data class OffTrailQuestion(
    val hikeId: HikeId,
    val trailTitle: String,
    val walkStartedAtEpochMillis: Long = 0L,
    val handOffFailed: Boolean = false
) {
    val walkKey: AskedWalkKey
        get() = AskedWalkKey(hikeId, walkStartedAtEpochMillis)
}

/**
 * Outcome of ending an active trail walk.
 */
sealed interface TrailWalkEnd {
    data class Kept(val walk: HikeWalk) : TrailWalkEnd

    data object Discarded : TrailWalkEnd

    data object Refused : TrailWalkEnd

    /** The targeted walk was no longer active when the end request ran under the engine lock. */
    data object Stale : TrailWalkEnd
}

/**
 * What handing a walk under way to a recording (*Record Instead*) came to: how the walk ended, and
 * the points a recording that takes over begins with. [seed] is `null` for a walk that covered
 * nothing, one whose line is no longer the one it was measured on, and any [end] that left the
 * walk under way ([TrailWalkEnd.Refused]) or was about another walk ([TrailWalkEnd.Stale]).
 */
data class TrailWalkHandOff(val end: TrailWalkEnd, val seed: RecordingSeed?)

/**
 * Outcome of a session-checked walk pause or resume request under the trail-walk engine lock.
 */
enum class TrailWalkPhaseChange {
    CHANGED,
    STALE,
    REFUSED,
    PERMISSION_DENIED
}

/**
 * Location permission condition preventing a trail walk from starting or resuming.
 */
enum class TrailWalkPermissionIssue {
    LOCATION_DENIED,
    PRECISE_LOCATION_REQUIRED
}

/**
 * Coarse UI/lifecycle state for trail following, separated from per-fix [TrailWalkProgressState]
 * so fix-rate progress updates never recompose screen-wide chrome or controls.
 */
data class TrailWalkSessionState(
    val walkedHikeId: HikeId? = null,
    val walkedHikeTitle: String = "",
    val phase: TrailWalkPhase? = null,
    val walkStartedAtEpochMillis: Long? = null,
    val startNotice: TrailWalkStartNotice? = null,
    val offTrailQuestion: OffTrailQuestion? = null,
    val lastEndedWalk: HikeWalk? = null,
    val isJunctionWarningsEnabled: Boolean = false,
    val isJunctionWarningsOffered: Boolean = false,
    val lastJunctionCue: JunctionCue? = null,
    val permissionIssue: TrailWalkPermissionIssue? = null,
    val junctionSpeechStatus: JunctionSpeechStatus = JunctionSpeechStatus.IDLE,
    /** How much of the walked line junction warnings were read for, so a missing graph is never silent. */
    val junctionCoverage: TrailJunctionCoverage = TrailJunctionCoverage.UNKNOWN,
    /**
     * The last walk change the engine confirmed for the phone to feel: a start, pause or resume
     * that took effect, an End's outcome, a walk that reached its end, or a refused change.
     */
    val hapticCue: ActivityHapticCue? = null
) {
    val isWalkActive: Boolean
        get() = walkedHikeId != null && phase != null

    val isFollowing: Boolean
        get() = walkedHikeId != null && phase == TrailWalkPhase.FOLLOWING

    val isPaused: Boolean
        get() = walkedHikeId != null && phase == TrailWalkPhase.PAUSED

    val activeWalkKey: AskedWalkKey?
        get() {
            val id = walkedHikeId
            val startedAt = walkStartedAtEpochMillis
            return if (isWalkActive && id != null && startedAt != null) {
                AskedWalkKey(id, startedAt)
            } else {
                null
            }
        }
}

/**
 * Fine per-fix trail-following progress read only by narrow leaf composables and map overlays.
 */
data class TrailWalkProgressState(
    val hikeId: HikeId? = null,
    val coveredFraction: Double = 0.0,
    val metersLeft: Double = 0.0,
    val secondsLeft: Double? = null,
    val timeLeftMark: WalkTimeLeftMark? = null,
    val lastMatchedDistanceMeters: Double? = null,
    val isOnRoute: Boolean = true,
    val followMarkerHikeId: HikeId? = null,
    val followMarkerDistanceMeters: Double? = null
)

/**
 * App-scoped trail-following engine shared between `:feature:hikes`, `:feature:walks`, `:app`,
 * and [RecordingForegroundService].
 */
@Suppress("TooManyFunctions")
interface TrailWalkController {
    val sessionState: StateFlow<TrailWalkSessionState>
    val progressState: StateFlow<TrailWalkProgressState>

    fun activeSeconds(): Double

    /**
     * Restores a walk saved before the process ended. Once per process: a later call (the shell's
     * launch, a cold shortcut, the Quick Settings tile) waits for the first to finish and then
     * returns, so whoever asks next sees the walk restored.
     */
    suspend fun restoreAtLaunch()

    fun attachForegroundHike(hike: Hike, profile: RouteProfile)

    /** The trail whose screen was opened last; kept when the screen closes, cleared when it is deleted. */
    val openedTrail: StateFlow<OpenedTrail?>
        get() = NO_OPENED_TRAIL

    /**
     * Starts following [hikeId] because the hiker arrived at it while OpenHikes was closed: a walk
     * saved before the process ended is restored first, and the start then follows the same rules
     * as one the trail's open screen makes (no recording or walk under way, *Follow This Trail* on,
     * precise location), with the same start notice.
     */
    suspend fun startOnArrival(hikeId: HikeId): TrailArrivalStart = TrailArrivalStart.NOT_STARTED

    fun detachForegroundHike(hikeId: HikeId)

    suspend fun startByHand(hikeId: HikeId): Boolean

    suspend fun pause(): Boolean

    suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange

    suspend fun resume(): Boolean

    suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange

    suspend fun endWalk(expectedWalk: AskedWalkKey? = null): TrailWalkEnd

    /**
     * Ends [expectedWalk] for a recording that takes over from it, building what the walk covered
     * into a [RecordingSeed] from the same state of the walk that ends, under one lock, so a fix
     * that lands meanwhile can never leave the points and the History row describing two walks.
     * The walk ends where it was last on its trail, which is where the seed's clock stops.
     */
    suspend fun handOffToRecording(expectedWalk: AskedWalkKey): TrailWalkHandOff =
        TrailWalkHandOff(end = endWalk(expectedWalk), seed = null)

    fun onAutoFollowChanged(hikeId: HikeId, enabled: Boolean)

    fun onHikeDeleted(hikeId: HikeId)

    fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<RouteCoordinate>)

    fun dismissStartNotice()

    fun keepFollowingAfterOffTrail(expectedWalk: AskedWalkKey? = null)

    fun consumeLastEndedWalk()

    fun consumeLastEndedWalk(walkId: String) {
        if (sessionState.value.lastEndedWalk?.id == walkId) {
            consumeLastEndedWalk()
        }
    }

    fun onLocationPermissionDenied(hasCoarse: Boolean)

    fun dismissPermissionIssue()

    /**
     * Stores whether junction warnings are on and, only once the setting is saved, applies it to
     * the walk: a failed write leaves warnings, their spoken prompt and the trail-data note as
     * they were. Returns whether the setting was saved; cancellation still propagates.
     */
    suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean

    fun retryJunctionSpeech() = Unit

    fun onAppForegrounded()
}

private val NO_OPENED_TRAIL: StateFlow<OpenedTrail?> = MutableStateFlow(null)
