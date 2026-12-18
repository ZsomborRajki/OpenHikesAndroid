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
import kotlinx.coroutines.flow.StateFlow

/**
 * Announcement shown over the map when an automatic walk begins from movement along a trail.
 */
data class TrailWalkStartNotice(val hikeId: HikeId, val title: String)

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
 *
 * [ascentLeftMeters] is the climb [secondsLeft] is timed from: what the line still climbs between
 * the last match and the end the walk is going for. Zero with no climb ahead, and `null` before a
 * first match and on a route with no heights.
 */
data class TrailWalkProgressState(
    val hikeId: HikeId? = null,
    val coveredFraction: Double = 0.0,
    val metersLeft: Double = 0.0,
    val secondsLeft: Double? = null,
    val ascentLeftMeters: Double? = null,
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

    /**
     * Stores a hike's *Follow This Trail* as [enabled] and, only once it is stored, applies it to
     * the walk: a failed write leaves the walk as it was. Returns whether it was stored;
     * cancellation still propagates, and a caller cancelled before the write returns leaves the walk
     * to the next copy of the hike it reads, whether the write landed or not. This is the only way
     * to change a stored hike's Follow value. Changes from every screen are stored and applied one
     * at a time, in the same order, so the walk always ends on the value the store ends on. From
     * then on the walk keeps the stored choice over the one in any copy of the hike it is given,
     * which may have been read before the change.
     */
    suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean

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
     * they were. Returns whether the setting was saved; cancellation still propagates. A saved
     * setting outranks any read of the settings the walk hears of later, which may have been read
     * before it was saved.
     */
    suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean

    fun retryJunctionSpeech() = Unit

    fun onAppForegrounded()
}
