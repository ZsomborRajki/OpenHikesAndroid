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

data class WatchJunctionAhead(val maneuver: JunctionManeuver, val metersAhead: Double)

/**
 * Follows one [WatchTrail] with the watch's own fixes, by the phone's rules: the same fix
 * acceptance ([LocationFixPolicy], the 75 m on-trail bar), the same matching onto walked legs
 * only ([RouteProfile.nearestPoint], with continuity and course), the same coverage and
 * reached-the-end rule ([TrailWalkCoverage], [TrailWalkRecord.reachesEnd]), and the same junction
 * warnings ([JunctionAnnouncer], parked more than [OffTrailPolicy.PARK_JUNCTION_FEED_METERS] off
 * the line until [resumeAfterGap]). Nothing here is a second set of rules; it only holds the
 * state the phone's trail walk holds, for a walk that records nothing.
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
    private val announcer = JunctionAnnouncer(trail.junctions)
    private var isJunctionFeedParked = false

    var reading: WatchFollowReading = WatchFollowReading(
        isOnTrail = null,
        coveredFraction = 0.0,
        metersLeft = trail.lengthMeters,
        nextJunction = null,
        hasReachedEnd = false
    )
        private set

    /** Where the hiker was last matched along the line the watch holds. */
    val lastMatchedLineMeters: Double?
        get() = record.lastFollowedDistanceMeters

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
        val projection = if (accepted) {
            profile.nearestPoint(
                coordinate = fix.coordinate,
                nearDistanceMeters = record.lastFollowedDistanceMeters,
                headingDegrees = LocationFixPolicy.course(fix)
            )
        } else {
            null
        }
        if (projection == null) return null
        val along = projection.distanceAlongRouteMeters
        val onTrail = projection.offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
        val cue = junctionCue(along, projection.offRouteMeters, onTrail, junctionWarningsEnabled)
        record = if (onTrail) {
            record.copy(
                coverage = record.coverage.withRecordedMatch(along, fix.horizontalAccuracyMeters),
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
     * The fixes stopped for a while (the app was closed and reopened, or permission came back):
     * nothing matched where the hiker went, so continuity is broken, and a junction feed parked
     * far off the line listens again, as the phone's does when its app comes back to the front.
     */
    fun resumeAfterGap() {
        record = record.copy(coverage = record.coverage.withBrokenContinuity())
        announcer.forgetPosition()
        isJunctionFeedParked = false
    }

    private fun junctionCue(along: Double, offRoute: Double, onTrail: Boolean, enabled: Boolean): JunctionCue? = when {
        !enabled || isJunctionFeedParked -> null
        offRoute > OffTrailPolicy.PARK_JUNCTION_FEED_METERS -> {
            isJunctionFeedParked = true
            announcer.forgetPosition()
            null
        }
        else -> announcer.advance(along, onTrail)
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
        val direction = announcer.direction ?: record.coverage.direction ?: TrailWalkDirection.TOWARDS_END
        val ahead = announcer.junctions.mapNotNull { junction ->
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
