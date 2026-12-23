package app.openhikes.core.model

/**
 * What the watch shows while it follows a trail.
 *
 * @property isOnTrail `null` until a fix has been matched or refused against the line.
 * @property metersLeft on the hike's own scale ([WatchTrail.lengthMeters]).
 * @property nextJunction the next junction ahead with a turn to make, on the hike's scale; `null`
 *   off the trail, before a position, or with none ahead.
 */
data class WatchFollowReading(
    val isOnTrail: Boolean?,
    val coveredFraction: Double,
    val metersLeft: Double,
    val nextJunction: WatchJunctionAhead?,
    val hasReachedEnd: Boolean
)

/**
 * Where the watch's last good fix put the hiker, for the map. Apart from [WatchFollowReading]
 * because it changes with every fix, and the figures, the tile and the watch face do not.
 *
 * @property courseDegrees the way the hiker was walking, from true north; `null` when standing.
 * @property nearestOnTrail the matched place on the line, [offTrailMeters] away.
 */
data class WatchFollowPosition(
    val coordinate: GeoCoordinate,
    val courseDegrees: Double?,
    val fixEpochMillis: Long,
    val nearestOnTrail: GeoCoordinate,
    val offTrailMeters: Double
)

data class WatchJunctionAhead(val maneuver: JunctionManeuver, val metersAhead: Double)

/**
 * Follows one [WatchTrail] with the watch's own fixes, by the phone's rules: the same fix
 * acceptance ([LocationFixPolicy], the 75 m on-trail bar), the same matching onto walked legs
 * only and onto the way back once the hiker has turned round ([FollowAnchor]), the same coverage and
 * reached-the-end rule ([TrailWalkCoverage], [TrailWalkRecord.reachesEnd]), and the same junction
 * warnings ([JunctionAnnouncer], parked more than [OffTrailPolicy.PARK_JUNCTION_FEED_METERS] off
 * the line until [listenForJunctionsAgain]). Nothing here is a second set of rules; it only holds the
 * state the phone's trail walk holds, for a walk that records nothing.
 *
 * What counts as a gap is the phone's rule too, read from the fixes alone and never from the app
 * being opened: after a lost signal, or location switched off for a while, the ground between two
 * matches is covered up to [TrailWalkPolicy.GAP_BOUND_METERS] along the line, since the hiker
 * probably walked it, and not beyond; a fix off the trail always leaves a gap.
 *
 * Distances are measured along the line the watch was sent and reported on the hike's scale.
 * Fed from one thread.
 */
class WatchTrailFollower(val trail: WatchTrail, startedAtEpochMillis: Long) {
    val profile: RouteProfile = RouteProfile.from(trail.route())
    private val scale: Double = profile.totalDistanceMeters.let { line ->
        if (line > 0.0 && trail.lengthMeters.isFinite() && trail.lengthMeters > 0.0) trail.lengthMeters / line else 1.0
    }
    private var record = TrailWalkRecord(
        hikeId = trail.hikeId,
        startedAtEpochMillis = startedAtEpochMillis,
        routeDistanceMeters = profile.totalDistanceMeters
    )
    private var anchor: FollowAnchor? = null

    /**
     * Only while the hiker wants warnings: turned off, it would hold the way they walked then, however
     * they went on. Turned on during a walk, it begins with the way they are walking.
     */
    private var announcer: JunctionAnnouncer? = null
    private var isJunctionFeedParked = false

    var reading: WatchFollowReading = WatchFollowReading(
        isOnTrail = null,
        coveredFraction = 0.0,
        metersLeft = trail.lengthMeters,
        nextJunction = null,
        hasReachedEnd = false
    )
        private set

    /** `null` until a fix has been placed against the line. */
    var position: WatchFollowPosition? = null
        private set

    /**
     * Takes one fix. Returns the junction warning it makes due, its distance on the hike's
     * scale, or `null`. A fix the phone would refuse changes nothing.
     */
    fun onFix(fix: LocationFix, nowEpochMillis: Long, junctionWarningsEnabled: Boolean): JunctionCue? {
        val accepted = !reading.hasReachedEnd &&
            LocationFixPolicy.accepts(
                fix = fix,
                maximumAgeSeconds = LocationFixPolicy.FOREGROUND_MAXIMUM_AGE_SECONDS,
                maximumHorizontalAccuracyMeters = RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS,
                nowEpochMillis = nowEpochMillis
            )
        val step = if (accepted) {
            FollowAnchor.advance(anchor, profile, fix)
        } else {
            FollowStep(anchor?.interrupted(), match = null)
        }
        anchor = step.anchor
        val projection = step.match ?: return null
        position = WatchFollowPosition(
            coordinate = fix.coordinate,
            courseDegrees = LocationFixPolicy.course(fix),
            fixEpochMillis = fix.timestampEpochMillis,
            nearestOnTrail = projection.projectedCoordinate,
            offTrailMeters = projection.offRouteMeters
        )
        val along = projection.distanceAlongRouteMeters
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        val cue = junctionCue(along, projection.offRouteMeters, onTrail, junctionWarningsEnabled)
        record = if (onTrail) {
            record.copy(
                coverage = record.coverage.withFollowed(along, step.leftLegAtMeters, fix.horizontalAccuracyMeters),
                lastMatchedAtEpochMillis = maxOf(fix.timestampEpochMillis, record.lastActivityAtEpochMillis),
                lastFollowedDistanceMeters = along
            )
        } else if (record.coverage.lastMatchedDistance != null) {
            record.copy(coverage = record.coverage.withBrokenContinuity())
        } else {
            record
        }
        reading = readingAt(onTrail = onTrail, reachedEnd = onTrail && record.reachesEnd(along))
        return cue?.let { it.copy(metersAhead = it.metersAhead?.times(scale)) }
    }

    /**
     * The hiker opened the app: a junction feed parked far off the line listens again, as the
     * phone's does. Nothing else changes: that the app was opened says nothing of where the hiker
     * went, so the coverage, the matched leg with its count of fixes against it, and what the
     * junction warnings know of the way walked all still hold.
     */
    fun listenForJunctionsAgain() {
        isJunctionFeedParked = false
    }

    private fun junctionCue(along: Double, offRoute: Double, onTrail: Boolean, enabled: Boolean): JunctionCue? {
        if (!enabled) {
            announcer = null
            return null
        }
        val warning = announcer
            ?: JunctionAnnouncer(trail.junctions, record.coverage.direction).also { announcer = it }
        return when {
            isJunctionFeedParked -> null
            offRoute > OffTrailPolicy.PARK_JUNCTION_FEED_METERS -> {
                isJunctionFeedParked = true
                warning.forgetPosition()
                null
            }
            else -> warning.advance(along, onTrail)
        }
    }

    private fun readingAt(onTrail: Boolean, reachedEnd: Boolean): WatchFollowReading {
        val position = record.lastFollowedDistanceMeters
        val metersLeft = if (reachedEnd) {
            0.0
        } else if (position == null) {
            trail.lengthMeters
        } else {
            WalkTimeLeft.metersAhead(position, record.coverage, profile.totalDistanceMeters) * scale
        }
        return WatchFollowReading(
            isOnTrail = onTrail,
            coveredFraction = record.coveredFraction,
            metersLeft = metersLeft,
            nextJunction = if (onTrail && !reachedEnd && position != null) nextJunction(position) else null,
            hasReachedEnd = reachedEnd
        )
    }

    private fun nextJunction(position: Double): WatchJunctionAhead? {
        val direction = announcer?.direction ?: record.coverage.direction ?: TrailWalkDirection.TOWARDS_END
        val ahead = trail.junctions.mapNotNull { junction ->
            val maneuver = junction.maneuver(direction) ?: return@mapNotNull null
            val meters = when (direction) {
                TrailWalkDirection.TOWARDS_END -> junction.distanceMeters - position
                TrailWalkDirection.TOWARDS_START -> position - junction.distanceMeters
            }
            if (meters >= 0.0) WatchJunctionAhead(maneuver, meters * scale) else null
        }
        return ahead.minByOrNull { it.metersAhead }
    }
}
