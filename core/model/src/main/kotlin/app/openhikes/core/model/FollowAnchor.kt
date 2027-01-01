package app.openhikes.core.model

import kotlin.math.abs

/**
 * Where one fix fell along the route, and the [anchor] to match the next one with.
 *
 * @property leftLegAtMeters where the same fix fell on the leg the follow was on until now, when
 *   [match] is the first on another leg; `null` otherwise. The way along the route between the two
 *   is not ground the hiker walked: [TrailWalkCoverage.withFollowed] decides what of it
 *   counts, and a walk waiting to start begins waiting afresh.
 * @property passedEnds set instead when the hiker walked to the new leg past the trailhead, where
 *   the trail's two ends meet. The ground from there is walked, and a start goes on waiting.
 */
data class FollowStep(
    val anchor: FollowAnchor?,
    val match: RouteProjection?,
    val leftLegAtMeters: Double? = null,
    val passedEnds: PassedEnds? = null
)

/** The end of the trail a hiker went out by, and the other end, beside it, where they came in again. */
data class PassedEnds(val leftAtMeters: Double, val enteredAtMeters: Double)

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
 * the walk never reaches its end. So each course is asked for a second opinion, and wins once
 * [FIXES_TO_DECIDE] fixes in a row put the hiker on another leg. One odd course, or a short look
 * back down the trail, changes nothing. Nor does a leg that runs neither the hiker's way
 * ([ALONG_DEGREES]) nor about along the leg they are on ([CROSSING_DEGREES]): a hiker leaving
 * for a viewpoint walks neither leg, and on a trail walked against the way it is stored no leg
 * under the hiker agrees with their course while one that crosses it may. iOS has neither rule.
 *
 * The second opinion keeps to the window around the last match, so a hiker who turns round far
 * short of the trail's own turn stays on the way out, going back to the start.
 *
 * ## Before the leg is settled
 *
 * The first fix is matched by its course alone, or without one as near the start as it can be, and
 * a walk picked up after a relaunch has only its last match. Any of them can be the wrong leg, far
 * outside the window. So until [FIXES_TO_DECIDE] courses in a row have agreed with the leg, the
 * second opinion searches the whole route. It still takes as many fixes to win: iOS lets the first
 * course decide alone, and one bad bearing then leaves the follow on the wrong leg for good.
 */
data class FollowAnchor(
    val distanceMeters: Double,
    /** How many fixes in a row had a course that agreed with the leg, until they settled it. */
    val agreeingFixes: Int = 0,
    /** How many fixes in a row had a course that picked another leg than continuity did. */
    val contraryFixes: Int = 0,
    /**
     * When the last matched fix was taken ([LocationFix.takenAtMillis]): the same fix delivered again
     * is no new evidence, and how far the hiker can have walked since depends on it.
     */
    val lastFixTakenAtMillis: Long? = null
) {
    /** It stays settled when the hiker stops for a photo. */
    private val isSettled: Boolean
        get() = agreeingFixes >= FIXES_TO_DECIDE

    /** The run of contrary fixes ended with one that could not be used or was off the trail. */
    fun interrupted(): FollowAnchor = if (contraryFixes == 0) this else copy(contraryFixes = 0)

    private fun agreeingFixesAfter(hasCourse: Boolean, isContrary: Boolean): Int = when {
        isSettled || !hasCourse -> agreeingFixes
        isContrary -> 0
        else -> agreeingFixes + 1
    }

    /**
     * Whether continuity itself read [match] on another leg: beside a trail that returns 5 m away the
     * way back can be in reach when the way out no longer is. A lost signal gives the hiker the time.
     */
    private fun isTooFarToWalk(match: RouteProjection, fix: LocationFix): Boolean =
        abs(match.distanceAlongRouteMeters - distanceMeters) > (walkableMeters(fix) ?: return false)

    /** How far along the trail the hiker can have come since the last match; `null` when that has no time. */
    private fun walkableMeters(fix: LocationFix): Double? = lastFixTakenAtMillis?.let { last ->
        TrailWalkPolicy.UNSEEN_TURN_METERS +
            (fix.takenAtMillis - last) / MILLIS_PER_SECOND * MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS
    }

    /**
     * The ends the hiker passed to get to [match], too far along the trail, when the way there round the
     * trailhead is short enough. A loop walked against the way it is stored begins like this: matches
     * stay at the start until the hiker is out of its reach, and then find them on the last stretch.
     */
    private fun endsPassedTo(match: RouteProjection, profile: RouteProfile, fix: LocationFix): PassedEnds? {
        val total = profile.totalDistanceMeters
        val ends = if (match.distanceAlongRouteMeters > distanceMeters) {
            PassedEnds(leftAtMeters = 0.0, enteredAtMeters = total)
        } else {
            PassedEnds(leftAtMeters = total, enteredAtMeters = 0.0)
        }
        val wayRound = abs(distanceMeters - ends.leftAtMeters) +
            PendingWalkStart.endsApartMeters(profile) +
            abs(ends.enteredAtMeters - match.distanceAlongRouteMeters)
        return ends.takeIf { wayRound <= (walkableMeters(fix) ?: return null) }
    }

    companion object {
        const val FIXES_TO_DECIDE = 3

        /** Two answers on one leg differ by meters of noise, on two legs by twice the way to the turn. */
        private const val CONTRARY_DISTANCE_METERS = 5.0

        /** How far from the hiker's course a leg they are walking may run: as far as a usable course may be off. */
        private const val ALONG_DEGREES = LocationFixPolicy.MAXIMUM_COURSE_ACCURACY_DEGREES

        /**
         * How much farther from the hiker's own line than the leg they are on another leg may run. A
         * way back runs along the way out; two legs of a switchback seldom come this close to it.
         */
        private const val CROSSING_DEGREES = 20.0

        private const val HALF_TURN_DEGREES = 180.0
        private const val MILLIS_PER_SECOND = 1_000.0

        /**
         * The anchor of a walk picked up again after a relaunch, last matched at [distanceMeters].
         * The hiker may have turned round meanwhile, so the leg is not settled.
         */
        fun restored(distanceMeters: Double): FollowAnchor = FollowAnchor(distanceMeters)

        /** Matches [fix], one [LocationFixPolicy] accepted, along [profile]. */
        fun advance(anchor: FollowAnchor?, profile: RouteProfile, fix: LocationFix): FollowStep {
            val course = LocationFixPolicy.course(fix)
            val steady = profile.nearestPoint(
                coordinate = fix.coordinate,
                nearDistanceMeters = anchor?.distanceMeters,
                headingDegrees = course.takeIf { anchor == null }
            )
            val lastFixAt = anchor?.lastFixTakenAtMillis
            return when {
                steady == null || !steady.isOnTrail() -> FollowStep(anchor?.interrupted(), steady)
                lastFixAt != null && fix.takenAtMillis <= lastFixAt -> FollowStep(anchor, steady)
                else -> weighed(
                    previous = anchor ?: FollowAnchor(steady.distanceAlongRouteMeters),
                    steady = steady,
                    contrary = if (anchor == null) null else contraryMatch(anchor, steady, profile, fix),
                    profile = profile,
                    fix = fix
                )
            }
        }

        /** Takes the course's answer once enough fixes in a row have given one, continuity's until then. */
        private fun weighed(
            previous: FollowAnchor,
            steady: RouteProjection,
            contrary: RouteProjection?,
            profile: RouteProfile,
            fix: LocationFix
        ): FollowStep {
            val run = if (contrary != null) previous.contraryFixes + 1 else 0
            val leg = contrary?.takeIf { run >= FIXES_TO_DECIDE }
            val match = leg ?: steady
            val jumps = leg == null && previous.isTooFarToWalk(steady, fix)
            val passedEnds = if (jumps) previous.endsPassedTo(steady, profile, fix) else null
            return FollowStep(
                anchor = FollowAnchor(
                    distanceMeters = match.distanceAlongRouteMeters,
                    agreeingFixes = if (leg != null) {
                        FIXES_TO_DECIDE
                    } else {
                        previous.agreeingFixesAfter(
                            LocationFixPolicy.course(fix) != null,
                            isContrary = contrary != null
                        )
                    },
                    contraryFixes = if (leg != null) 0 else run,
                    lastFixTakenAtMillis = fix.takenAtMillis
                ),
                match = match,
                leftLegAtMeters = when {
                    leg != null -> steady.distanceAlongRouteMeters
                    jumps && passedEnds == null -> previous.distanceMeters
                    else -> null
                },
                passedEnds = passedEnds
            )
        }

        /** Where the course puts [fix], when that is on another leg than [steady] and one the hiker may walk. */
        private fun contraryMatch(
            anchor: FollowAnchor,
            steady: RouteProjection,
            profile: RouteProfile,
            fix: LocationFix
        ): RouteProjection? {
            val course = LocationFixPolicy.course(fix) ?: return null
            return profile.nearestPoint(
                coordinate = fix.coordinate,
                nearDistanceMeters = anchor.distanceMeters,
                headingDegrees = course,
                searchesWholeRoute = !anchor.isSettled
            )?.takeIf { opinion ->
                val apart = abs(opinion.distanceAlongRouteMeters - steady.distanceAlongRouteMeters)
                opinion.isOnTrail() &&
                    apart > CONTRARY_DISTANCE_METERS &&
                    opinion.degreesFrom(course) <= ALONG_DEGREES &&
                    opinion.degreesFromLine(course) <= steady.degreesFromLine(course) + CROSSING_DEGREES
            }
        }

        private fun RouteProjection.degreesFrom(course: Double): Double =
            RouteGeometry.bearingDifference(legBearingDegrees ?: course, course)

        /** The angle between the leg and a hiker walking [course], whichever way along it they walk. */
        private fun RouteProjection.degreesFromLine(course: Double): Double =
            degreesFrom(course).let { minOf(it, HALF_TURN_DEGREES - it) }

        private fun RouteProjection.isOnTrail(): Boolean = offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
    }
}
