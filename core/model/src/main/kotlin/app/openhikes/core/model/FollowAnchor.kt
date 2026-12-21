package app.openhikes.core.model

import kotlin.math.abs

/** Where one fix fell along the route, and the [anchor] to match the next one with. */
data class FollowStep(val anchor: FollowAnchor?, val match: RouteProjection?)

/**
 * What a follow carries from one fix to the next to tell apart legs on the same ground: where the
 * last fix matched, and what the hiker's course has said about it. The phone's trail walk and the
 * watch's follow both match through [advance]. Ported from iOS's `FollowAnchor`.
 *
 * ## The way back
 *
 * Continuity settles which leg a fix is on, so noise cannot flip a hiker between two. On a trail
 * that returns along the same path both legs are equally near the last match at the turn, though,
 * and continuity alone goes back down the way out with the hiker: progress stops near half, and
 * the walk never reaches its end. So once a course has settled the leg, each later course is asked
 * for a second opinion, and wins once [CONTRARY_FIXES_TO_SWITCH] fixes in a row put the hiker on
 * another leg. One odd course, or a short look back down the trail, changes nothing. Nor does a leg
 * that only crosses the hiker's: on a trail walked against the way it is stored, no leg under the
 * hiker agrees with their course, and one that crosses it would ([CROSSING_DEGREES], which iOS
 * does not have).
 *
 * The second opinion keeps to the window around the last match, so a hiker who turns round far
 * short of the trail's own turn stays on the way out, going back to the start.
 *
 * ## The first match
 *
 * Without a course the first fix is matched as near the start as it can be. That is an assumption,
 * and the first fix that carries a course decides the leg afresh, over the whole route.
 */
data class FollowAnchor(
    val distanceMeters: Double,
    /** Whether a course has settled the leg. It stays settled when the hiker stops for a photo. */
    val isCourseConfirmed: Boolean,
    /** How many fixes in a row had a course that picked another leg than continuity did. */
    val contraryFixes: Int = 0,
    /** When the last matched fix was taken: the same fix delivered again is no new evidence. */
    val lastFixAtEpochMillis: Long? = null
) {
    /** The run of contrary fixes ended with one that could not be used or was off the trail. */
    fun interrupted(): FollowAnchor = if (contraryFixes == 0) this else copy(contraryFixes = 0)

    companion object {
        const val CONTRARY_FIXES_TO_SWITCH = 3

        /** Two answers on one leg differ by meters of noise, on two legs by twice the way to the turn. */
        private const val CONTRARY_DISTANCE_METERS = 5.0

        /** How much farther from the hiker's own line than the leg they are on another leg may run. */
        private const val CROSSING_DEGREES = 30.0

        private const val HALF_TURN_DEGREES = 180.0

        /**
         * The anchor of a walk picked up again after a relaunch, last matched at [distanceMeters]:
         * the hiker may have turned round meanwhile, so the next course decides the leg.
         */
        fun restored(distanceMeters: Double): FollowAnchor =
            FollowAnchor(distanceMeters = distanceMeters, isCourseConfirmed = false)

        /** Matches [fix], one [LocationFixPolicy] accepted, along [profile]. */
        fun advance(anchor: FollowAnchor?, profile: RouteProfile, fix: LocationFix): FollowStep {
            val course = LocationFixPolicy.course(fix)
            val decidesLeg = course != null && anchor?.isCourseConfirmed != true
            val steady = profile.nearestPoint(
                coordinate = fix.coordinate,
                nearDistanceMeters = anchor?.distanceMeters,
                headingDegrees = course.takeIf { decidesLeg },
                searchesWholeRoute = decidesLeg
            )
            val lastFixAt = anchor?.lastFixAtEpochMillis
            return when {
                steady == null || !steady.isOnTrail() -> FollowStep(anchor?.interrupted(), steady)
                lastFixAt != null && fix.timestampEpochMillis <= lastFixAt -> FollowStep(anchor, steady)
                else -> {
                    val contrary = if (decidesLeg) null else contraryMatch(anchor, steady, profile, fix)
                    val run = if (contrary != null && anchor != null) anchor.contraryFixes + 1 else 0
                    val switches = run >= CONTRARY_FIXES_TO_SWITCH
                    val match = contrary.takeIf { switches } ?: steady
                    FollowStep(
                        anchor = FollowAnchor(
                            distanceMeters = match.distanceAlongRouteMeters,
                            isCourseConfirmed = anchor?.isCourseConfirmed == true || course != null,
                            contraryFixes = if (switches) 0 else run,
                            lastFixAtEpochMillis = fix.timestampEpochMillis
                        ),
                        match = match
                    )
                }
            }
        }

        /** Where the course puts [fix], when that is on another leg than [steady] and one the hiker may walk. */
        private fun contraryMatch(
            anchor: FollowAnchor?,
            steady: RouteProjection,
            profile: RouteProfile,
            fix: LocationFix
        ): RouteProjection? {
            val course = LocationFixPolicy.course(fix) ?: return null
            return profile.nearestPoint(
                coordinate = fix.coordinate,
                nearDistanceMeters = anchor?.distanceMeters,
                headingDegrees = course
            )?.takeIf { opinion ->
                val apart = abs(opinion.distanceAlongRouteMeters - steady.distanceAlongRouteMeters)
                opinion.isOnTrail() &&
                    apart > CONTRARY_DISTANCE_METERS &&
                    opinion.degreesFromLine(course) <= steady.degreesFromLine(course) + CROSSING_DEGREES
            }
        }

        /** The angle between the leg and a hiker walking [course], whichever way along it they walk. */
        private fun RouteProjection.degreesFromLine(course: Double): Double {
            val difference = RouteGeometry.bearingDifference(legBearingDegrees ?: course, course)
            return minOf(difference, HALF_TURN_DEGREES - difference)
        }

        private fun RouteProjection.isOnTrail(): Boolean = offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
    }
}
