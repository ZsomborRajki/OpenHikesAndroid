package app.openhikes.wear

import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchFollowPosition
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneReach
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchTrail
import app.openhikes.wear.follow.ShownJunctionCue
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchWalkClock
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * What the watch's goldens show: a hike past the hour on the Thumsee trails, with a trail name as
 * long as the phone's matcher sends. Shared by the screens and the tile, so they show one walk.
 */
object WatchScreenshotFixtures {
    /** The watch's monotonic clock in every golden; readings arrive at it, so clocks stand still. */
    const val NOW_MONOTONIC_MILLIS = 0L

    /** The wall clock in every golden of the watch's own walk: 10:10 UTC, as the curved time shows. */
    const val NOW_EPOCH_MILLIS = 1_781_518_200_000L

    val zone: ZoneId = ZoneOffset.UTC

    private const val NOW_ELAPSED_MILLIS = 5_000_000L

    fun phoneHike(state: WatchPhoneRecordingState, isAutoPaused: Boolean = false): WatchPhoneLinkState =
        WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = state,
                elapsedSeconds = 3_754.0,
                distanceMeters = 5_230.0,
                distanceUnit = DistanceUnit.METRIC,
                trailName = "Kienbergklamm to Thumsee",
                isAutoPaused = isAutoPaused,
                updatedAtEpochMillis = 1L,
                recordingToken = "session-1"
            ),
            atMonotonicMillis = NOW_MONOTONIC_MILLIS
        )

    /** The same walk recorded on the watch alone, its clock read at [NOW_EPOCH_MILLIS]. */
    fun watchWalk(
        isPaused: Boolean = false,
        trailName: String = "Kienbergklamm to Thumsee"
    ): WatchRecordingState.Active = WatchRecordingState.Active(
        walkId = "walk-1",
        clock = WatchWalkClock(
            activeMillisAtAnchor = 3_754_000L,
            anchorEpochMillis = NOW_EPOCH_MILLIS,
            isRunning = !isPaused
        ),
        distanceMeters = 5_230.0,
        trailName = trailName,
        hasFix = true,
        climbMeters = 342.0,
        averageSpeedMps = 5_230.0 / 3_754.0
    )

    val phoneOutOfReach: WatchPhoneLinkState = WatchPhoneLinkState(reach = WatchPhoneReach.OUT_OF_REACH)

    val loopTrail: WatchTrail = trail(hikeId = "thumsee-loop", title = "Thumsee Loop", lengthMeters = 4_830.0)

    /** A long trail name. */
    const val RIDGE_NAME = "Kienbergklamm and Ristfeuchthorn ridge"

    /** The longest name the tile's estimate shows beside 5.2 km on a small watch at the default font size. */
    const val LONGEST_TILE_NAME = "Kienbergklamm and Ristfeuchthorn hut"

    val ridgeTrail: WatchTrail = trail(hikeId = "kienberg-ridge", title = RIDGE_NAME, lengthMeters = 11_400.0)

    /** Following [trail] a quarter of the way along, with a fork to keep left at 140 m ahead. */
    fun following(trail: WatchTrail = loopTrail, cue: ShownJunctionCue? = null): TrailFollowState = TrailFollowState(
        hikeId = trail.hikeId,
        title = trail.title,
        reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.25,
            metersLeft = 3_620.0,
            nextJunction = WatchJunctionAhead(JunctionManeuver.KEEP_LEFT, 140.0),
            hasReachedEnd = false
        ),
        cue = cue
    )

    /** The clock the age of a position is told by, in every golden. */
    fun elapsedRealtimeMillis(): Long = NOW_ELAPSED_MILLIS

    /** Where the hiker was [secondsAgo], which past half a minute is no longer where they are. */
    fun hiker(
        at: GeoCoordinate,
        secondsAgo: Int,
        nearestOnTrail: GeoCoordinate = at,
        offTrailMeters: Double = 0.0
    ): WatchFollowPosition = WatchFollowPosition(
        coordinate = at,
        courseDegrees = null,
        fixEpochMillis = NOW_EPOCH_MILLIS,
        takenAtMillis = NOW_ELAPSED_MILLIS - secondsAgo * 1_000L,
        nearestOnTrail = nearestOnTrail,
        offTrailMeters = offTrailMeters
    )

    private fun trail(hikeId: String, title: String, lengthMeters: Double) = WatchTrail(
        hikeId = hikeId,
        title = title,
        points = listOf(GeoCoordinate(47.69, 12.83), GeoCoordinate(47.70, 12.84)),
        pauseIndices = emptyList(),
        junctions = listOf(TrailJunction(1_350.0, JunctionManeuver.KEEP_LEFT, JunctionManeuver.KEEP_RIGHT)),
        lengthMeters = lengthMeters,
        toleranceMeters = 2.0,
        sentAtEpochMillis = 1L,
        distanceUnit = DistanceUnit.METRIC
    )
}
