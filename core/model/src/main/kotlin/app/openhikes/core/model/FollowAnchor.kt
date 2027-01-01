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
 * for a viewpoint walks neither leg. iOS has neither rule.
 *
 * The second opinion keeps to the window around the last match, so a hiker who turns round far
 * short of the trail's own turn stays on the way out, going back to the start.
 *
 * ## Against the way the trail is stored
 *
 * That hiker, and one who began at the trail's end, walk every leg against the way it is stored. On
 * switchbacks the leg that does run their way is then the one beside theirs, and the second opinion
 * would take them there. So once [TURNED_FIXES] courses in a row run straight against the leg and no
 * other leg is under the hiker, the follow [walksAgainst] the trail, and expects the next legs to run
 * against the hiker's course too. iOS has no such rule.
 *
 * On a trail that returns along the same path this is the wrong guess, made where noise or a gap
 * between the two legs hid the way back. The follow leaves for a leg that runs the hiker's way once
 * that one is as near as their own ([AS_NEAR_METERS]): the way back is, and the next leg of a
 * switchback is not, unless the two are closer than GPS can tell apart. A hiker who turns round on a
 * switchback is still read on the leg beside theirs at first: that looks like a trail's own way back.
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
    val lastFixTakenAtMillis: Long? = null,
    /** The hiker walks the trail from its end to its start. */
    val walksAgainst: Boolean = false,
    /** How many fixes in a row had a course straight against what [walksAgainst] says, and no other leg. */
    val turnedFixes: Int = 0
) {
    /** It stays settled when the hiker stops for a photo. */
    private val isSettled: Boolean
        get() = agreeingFixes >= FIXES_TO_DECIDE

    /** The runs of fixes ended with one that could not be used, had no course or was off the trail. */
    fun interrupted(): FollowAnchor =
        if (contraryFixes == 0 && turnedFixes == 0) this else copy(contraryFixes = 0, turnedFixes = 0)

    private fun agreed(): FollowAnchor =
        interrupted().copy(agreeingFixes = if (isSettled) agreeingFixes else agreeingFixes + 1)

    private fun contradicted(): FollowAnchor =
        copy(contraryFixes = contraryFixes + 1, turnedFixes = 0, agreeingFixes = if (isSettled) agreeingFixes else 0)

    private fun settled(walksAgainst: Boolean): FollowAnchor =
        interrupted().copy(agreeingFixes = FIXES_TO_DECIDE, walksAgainst = walksAgainst)

    /** The hiker walks straight against the way the follow took them to walk; enough fixes turn it round. */
    private fun turned(): FollowAnchor {
        val needed = if (isSettled && !walksAgainst) TURNED_FIXES else FIXES_TO_DECIDE
        return if (turnedFixes + 1 >= needed) {
            settled(walksAgainst = !walksAgainst)
        } else {
            copy(contraryFixes = 0, turnedFixes = turnedFixes + 1)
        }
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

    /** Takes the course's answer once enough fixes in a row have given one, continuity's until then. */
    private fun weighed(steady: RouteProjection, course: Double, profile: RouteProfile, fix: LocationFix): FollowStep {
        val way = if (walksAgainst) course.turnedRound() else course
        val sought = legSought(steady, course, way)
        val other = otherLeg(steady, sought, profile, fix)
        val contrary = other?.takeIf { leg ->
            leg.mayBeWalked(sought.way, insteadOf = steady) &&
                (sought.fartherByMeters?.let { fix.metersFarther(leg, steady, sought.way, profile) <= it } ?: true)
        }
        val isTurned = steady.degreesFrom(way) >= HALF_TURN_DEGREES - ALONG_DEGREES &&
            (other == null || walksAgainst)
        return when {
            contrary == null && isTurned -> movedTo(steady, turned(), profile, fix)
            contrary == null -> movedTo(steady, agreed(), profile, fix)
            contraryFixes + 1 < FIXES_TO_DECIDE -> movedTo(steady, contradicted(), profile, fix)
            // Round a hairpin: the next leg is the trail walked on, as continuity reads it.
            walksAgainst && sought.way == way -> movedTo(contrary, settled(walksAgainst = true), profile, fix)
            else -> FollowStep(
                anchor = settled(walksAgainst = false).at(contrary, fix),
                match = contrary,
                leftLegAtMeters = steady.distanceAlongRouteMeters
            )
        }
    }

    /** The leg that would speak against [steady]: for a hiker walking against the trail on theirs, the way back. */
    private fun legSought(steady: RouteProjection, course: Double, way: Double): LegSought = when {
        !walksAgainst -> LegSought(way, CONTRARY_DISTANCE_METERS, fartherByMeters = null)
        steady.degreesFrom(way) < RIGHT_ANGLE_DEGREES ->
            LegSought(course, PAST_THE_HAIRPIN_METERS, fartherByMeters = AS_NEAR_METERS)
        else -> LegSought(way, CONTRARY_DISTANCE_METERS, fartherByMeters = 0.0)
    }

    private fun at(match: RouteProjection, fix: LocationFix): FollowAnchor =
        copy(distanceMeters = match.distanceAlongRouteMeters, lastFixTakenAtMillis = fix.takenAtMillis)

    /** The step to [match], where the hiker walked along the trail unless it is too far for that. */
    private fun movedTo(
        match: RouteProjection,
        next: FollowAnchor,
        profile: RouteProfile,
        fix: LocationFix
    ): FollowStep {
        val jumps = isTooFarToWalk(match, fix)
        val passedEnds = if (jumps) endsPassedTo(match, profile, fix) else null
        return FollowStep(
            anchor = next.at(match, fix),
            match = match,
            leftLegAtMeters = distanceMeters.takeIf { jumps && passedEnds == null },
            passedEnds = passedEnds
        )
    }

    /** Where a hiker walking the way of the leg [sought] would be read, when that is another than [steady]. */
    private fun otherLeg(
        steady: RouteProjection,
        sought: LegSought,
        profile: RouteProfile,
        fix: LocationFix
    ): RouteProjection? = profile.nearestPoint(
        coordinate = fix.coordinate,
        nearDistanceMeters = distanceMeters,
        headingDegrees = sought.way,
        searchesWholeRoute = !isSettled
    )?.takeIf {
        it.isOnTrail() && abs(it.distanceAlongRouteMeters - steady.distanceAlongRouteMeters) > sought.apartMeters
    }

    /**
     * A leg that runs [way], more than [apartMeters] along the trail from the match, and no more than
     * [fartherByMeters] farther from the hiker than the leg they are on, when that is asked.
     */
    private class LegSought(val way: Double, val apartMeters: Double, val fartherByMeters: Double?)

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

        /**
         * How many courses straight against a settled leg make the hiker one who walks against the trail:
         * about a minute's walk. The two ways of an out-and-back that drift apart meet again sooner.
         */
        private const val TURNED_FIXES = 12

        /** How much farther than their own leg the way back may be for a hiker who walks against the trail. */
        private const val AS_NEAR_METERS = 5.0

        /** Nearer along the trail than this, the hiker is at a hairpin, where both its legs are as near. */
        private const val PAST_THE_HAIRPIN_METERS = 100.0

        private const val RIGHT_ANGLE_DEGREES = 90.0
        private const val HALF_TURN_DEGREES = 180.0
        private const val FULL_TURN_DEGREES = 360.0
        private const val MILLIS_PER_SECOND = 1_000.0

        /**
         * The anchor of a walk picked up again after a relaunch, last matched at [distanceMeters] on
         * its way in [direction]. The hiker may have turned round meanwhile, so the leg is not settled.
         */
        fun restored(distanceMeters: Double, direction: TrailWalkDirection? = null): FollowAnchor =
            FollowAnchor(distanceMeters, walksAgainst = direction == TrailWalkDirection.TOWARDS_START)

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
                anchor == null -> FollowAnchor(steady.distanceAlongRouteMeters).let {
                    it.movedTo(steady, if (course != null) it.agreed() else it, profile, fix)
                }
                course == null -> anchor.movedTo(steady, anchor.interrupted(), profile, fix)
                else -> anchor.weighed(steady, course, profile, fix)
            }
        }

        private fun RouteProjection.mayBeWalked(way: Double, insteadOf: RouteProjection): Boolean =
            degreesFrom(way) <= ALONG_DEGREES &&
                degreesFromLine(way) <= insteadOf.degreesFromLine(way) + CROSSING_DEGREES

        /** How much farther the hiker is from the leg at [other], which runs [way], than from theirs. */
        private fun LocationFix.metersFarther(
            other: RouteProjection,
            steady: RouteProjection,
            way: Double,
            profile: RouteProfile
        ): Double = profile.offLegMeters(coordinate, other, way) -
            profile.offLegMeters(coordinate, steady, way.turnedRound())

        private fun Double.turnedRound(): Double = (this + HALF_TURN_DEGREES) % FULL_TURN_DEGREES

        private fun RouteProjection.degreesFrom(course: Double): Double =
            RouteGeometry.bearingDifference(legBearingDegrees ?: course, course)

        /** The angle between the leg and a hiker walking [course], whichever way along it they walk. */
        private fun RouteProjection.degreesFromLine(course: Double): Double =
            degreesFrom(course).let { minOf(it, HALF_TURN_DEGREES - it) }

        private fun RouteProjection.isOnTrail(): Boolean = offRouteMeters <= RouteProfile.FOLLOW_MATCH_THRESHOLD_METERS
    }
}
