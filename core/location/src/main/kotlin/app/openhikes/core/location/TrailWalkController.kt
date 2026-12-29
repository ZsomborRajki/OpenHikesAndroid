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
import app.openhikes.core.model.TrailWalkDirection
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

/**
 * The armed trail the hiker arrived at while OpenHikes was closed, whose walk waits for them to set
 * off along it ([app.openhikes.core.model.ArrivalConfirmation]). Its notification says so.
 */
data class ArrivingTrail(val hikeId: HikeId, val title: String, val arrivalId: String = "")

/** What an arrival at the armed trail, noticed with OpenHikes closed, came to. */
enum class TrailArrivalStart {
    /** Waiting, in the location foreground service, for the hiker to set off; no walk yet. */
    CONFIRMING,

    /** Nothing started: a walk, recording, or another arrival already under way, or the trail can't be followed. */
    NOT_STARTED,

    /** Android refused the foreground service, so the arrival could not be followed up. */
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
 * Location condition preventing a trail walk from starting or resuming: a missing permission, or
 * [LOCATION_UNAVAILABLE] when the phone has no provider that would take the registration. Location
 * switched off prevents neither: the walk waits for it ([TrailWalkSessionState.isLocationOff]).
 */
enum class TrailWalkPermissionIssue {
    LOCATION_DENIED,
    PRECISE_LOCATION_REQUIRED,
    LOCATION_UNAVAILABLE
}

/** The explanation a refused registration leaves for the hiker, or null when Android took it. */
internal fun LocationRegistrationResult.trailWalkIssue(): TrailWalkPermissionIssue? = when (this) {
    is LocationRegistrationResult.PermissionDenied ->
        if (status == LocationPermissionStatus.GRANTED_COARSE) {
            TrailWalkPermissionIssue.PRECISE_LOCATION_REQUIRED
        } else {
            TrailWalkPermissionIssue.LOCATION_DENIED
        }
    is LocationRegistrationResult.ProviderUnavailable -> TrailWalkPermissionIssue.LOCATION_UNAVAILABLE
    LocationRegistrationResult.Registered,
    LocationRegistrationResult.LocationOff -> null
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
    /** The durable id of the walk under way ([app.openhikes.core.model.TrailWalkRecord.durableWalkId]). */
    val walkId: String? = null,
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
    val hapticCue: ActivityHapticCue? = null,
    /** An arrival at the armed trail waiting for the hiker to set off; never set while a walk is. */
    val arrivingTrail: ArrivingTrail? = null,
    /**
     * Where the hiker is may not leave the phone for trail following now: OpenHikes is not on
     * screen, and no walk is under way that they have had it open for. An arrival being confirmed
     * and the walk it starts are followed on what the phone holds until the app is opened.
     */
    val usesPhoneDataOnly: Boolean = false,
    /**
     * Whether Android took the request for fixes since the walk last started or went on. A
     * following [phase] is published a moment earlier, while the start can still be refused.
     */
    val isLocationConfirmed: Boolean = false,
    /**
     * The walk waits because Location is switched off on the phone: a [TrailWalkPhase.PAUSED] the
     * hiker did not ask for, which the engine ends by itself once Location is back on.
     */
    val isLocationOff: Boolean = false
) {
    val isWalkActive: Boolean
        get() = walkedHikeId != null && phase != null

    /** Whether the location service runs for an arrival that has not become a walk yet. */
    val isConfirmingArrival: Boolean
        get() = arrivingTrail != null

    val isFollowing: Boolean
        get() = walkedHikeId != null && phase == TrailWalkPhase.FOLLOWING

    /** Following, with the service and location behind it: no longer a start that may yet fail. */
    val isRunning: Boolean
        get() = isFollowing && isLocationConfirmed

    val isPaused: Boolean
        get() = walkedHikeId != null && phase == TrailWalkPhase.PAUSED

    /**
     * The phase its pause control acts on. A walk waiting for Location goes on by itself, so what
     * the hiker can ask of it is to pause, as of one that is following.
     */
    val controlPhase: TrailWalkPhase?
        get() = if (isLocationOff) TrailWalkPhase.FOLLOWING else phase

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
 * [followMarkerRouteRevision] identifies the line for [followMarkerDistanceMeters], including
 * during preview when no active walk supplies a [routeRevision].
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
    val followMarkerDistanceMeters: Double? = null,
    val followMarkerRouteRevision: String? = null,
    val direction: TrailWalkDirection? = null,
    val routeRevision: String? = null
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
     * returns, so whoever asks next sees the walk restored. One left beside a recording that is
     * already back is ended into its trail's History instead: the recording comes first.
     */
    suspend fun restoreAtLaunch()

    /** Selects a detail whose line is not yet available. Only [attachForegroundHike] enables preview. */
    fun selectForegroundHike(hikeId: HikeId)

    /**
     * [generation] is the library generation from before the detail began reading [hike].
     * Back replays that value with the profile. An untagged copy needs verification after a restore.
     */
    fun attachForegroundHike(hike: Hike, profile: RouteProfile, generation: Long? = null)

    /** The trail whose screen was opened last; kept when the screen closes, cleared when it is deleted. */
    val openedTrail: StateFlow<OpenedTrail?>
        get() = NO_OPENED_TRAIL

    /**
     * The hiker arrived at [hike], the armed trail, while OpenHikes was closed. A walk saved before
     * the process ended is restored first; then, under the rules the trail's open screen starts a
     * walk by (no recording or walk under way, *Follow This Trail* on, precise location), the
     * location foreground service is asked for at once, inside the few seconds Android allows a
     * location delivery to start one, showing that the hiker is near the trail. No walk starts
     * here: GPS fixes then confirm the hiker setting off along it, the way they do on the open
     * screen, or the confirmation gives up after a short while and leaves nothing behind
     * ([app.openhikes.core.model.ArrivalConfirmation]). The tracker passes the library
     * [generation] from before its read so a restore can't inherit this delivery.
     */
    suspend fun confirmArrival(hike: Hike, generation: Long? = null): TrailArrivalStart = TrailArrivalStart.NOT_STARTED

    /**
     * The hiker said *Not Now* to the arrival waiting for them to set off: it ends at once, as if
     * it had given up, leaving no walk and stopping the service unless something else needs it.
     * The trail stays armed for an arrival after the hiker has been away again. The same goes for one
     * waiting as they turn *Background Trail Tracking* off, except that nothing stays armed then.
     */
    suspend fun dismissArrival() = Unit

    /**
     * Dismisses the arrival waiting for the hiker to set off only if it still matches
     * [expectedHikeId] and [expectedArrivalId] under the engine lock. Returns `true` when that
     * arrival was dismissed, `false` when stale or missing.
     */
    suspend fun dismissArrival(expectedHikeId: HikeId, expectedArrivalId: String): Boolean = false

    /** Ends the arrival waiting for the hiker to set off if its time is up; otherwise nothing. */
    suspend fun giveUpArrivalIfDue() = Unit

    fun detachForegroundHike(hikeId: HikeId)

    /**
     * Starts following [hikeId], once the walk's first checkpoint is stored; whether it did. A caller
     * canceled before then has taken its start back, and nothing is left of it, on disk either. After
     * that the start is carried through, as a pause, a resume or an end is as soon as it is begun: the
     * screen that asked may close, and what the walk is must still be what is stored of it.
     * Pass the displayed hike's [expectedGeneration] when a tap may have waited for permission.
     */
    suspend fun startByHand(hikeId: HikeId, expectedGeneration: Long? = null): Boolean

    suspend fun pause(): Boolean

    suspend fun pause(expectedWalk: AskedWalkKey): TrailWalkPhaseChange

    suspend fun resume(): Boolean

    suspend fun resume(expectedWalk: AskedWalkKey): TrailWalkPhaseChange

    /**
     * Pauses [expectedWalk] only while the walk under way is that walk with the durable id
     * [expectedWalkId], checked under the engine lock: a notification action names one exact walk.
     */
    suspend fun pause(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        TrailWalkPhaseChange.STALE

    /** Resumes only the exact walk [expectedWalk] with the durable id [expectedWalkId]; see [pause]. */
    suspend fun resume(expectedWalk: AskedWalkKey, expectedWalkId: String): TrailWalkPhaseChange =
        TrailWalkPhaseChange.STALE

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
     * to the next copy of the hike it reads, whether the write landed or not. Changes from every screen and
     * [commitSyncedFollow] are stored and applied one
     * at a time, in the same order, so the walk always ends on the value the store ends on. From
     * then on the walk keeps the stored choice over the one in any copy of the hike it is given,
     * which may have been read before the change. Pass the displayed hike's [expectedGeneration]
     * before queueing a save so a restore cannot inherit the tap.
     */
    suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean, expectedGeneration: Long? = null): Boolean

    /**
     * Commit a download under the same lock as a local Follow change. The caller can cancel
     * while [commit] waits for the route writer. Once admitted, [commit] finishes its transaction
     * and returns the result even on disconnect, so the walk can apply the stored choice.
     */
    suspend fun commitSyncedFollow(hikeId: HikeId, enabled: Boolean, commit: suspend () -> Boolean): Boolean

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
     * they were. Returns whether the setting was saved; cancellation still propagates, but a save
     * already begun is finished and applied first. A saved setting outranks any read of the settings
     * the walk hears of later, which may have been read before it was saved.
     */
    suspend fun setJunctionWarningsEnabled(enabled: Boolean): Boolean

    fun retryJunctionSpeech() = Unit

    fun onAppForegrounded()

    /** Also covers the redraw after a background walk has cleared its final position. */
    fun keepsWidgetMapsOnPhone(): Boolean = keepsPositionOnPhone()

    /**
     * Whether trail following keeps where the hiker is on the phone right now: OpenHikes is not on
     * screen, and no walk is under way that they have had it open for. Unlike
     * [TrailWalkSessionState.usesPhoneDataOnly], which is as old as the last published state, this
     * knows at once that the screen went.
     */
    fun keepsPositionOnPhone(): Boolean = sessionState.value.usesPhoneDataOnly

    /**
     * OpenHikes left the screen: an open trail screen stops watching GPS for its walk to start.
     * A walk under way, or an arrival being confirmed, keeps its location in the service.
     */
    fun onAppBackgrounded() = Unit
}

private val NO_OPENED_TRAIL: StateFlow<OpenedTrail?> = MutableStateFlow(null)
