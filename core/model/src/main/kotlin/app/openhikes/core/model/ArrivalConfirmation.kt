package app.openhikes.core.model

/**
 * What an arrival at the armed trail, noticed while OpenHikes was closed, waits for before a walk
 * starts: the hiker setting off along it, on the same evidence the trail's open screen asks for.
 *
 * ## The same rule as in the app
 *
 * A background delivery is one fix, often from Wi-Fi or a cell tower, with no speed, minutes old:
 * it can say the hiker is near the line, never that they are walking it. So an arrival only starts
 * this confirmation. The phone's GPS then runs, in the `location` foreground service with a
 * notification that says the hiker is near the trail and following starts when they set off, and
 * each fix is fed to the [PendingWalkStart] the open screen uses: the walk starts once fixes have
 * moved outward along the route [PendingWalkStart.CONFIRMING_METERS] in
 * [PendingWalkStart.CONFIRMING_STEPS] steps, and starts at the moment the hiker set off.
 *
 * How long it has run, and whether a fix was taken after it began, are told on the device's elapsed
 * realtime, which no change of the wall clock moves and which counts on while the phone sleeps: GPS
 * runs for [GIVE_UP_AFTER_MILLIS] at most.
 *
 * On top of that rule, which trusts a screen the hiker is looking at, four things the closed app
 * cannot see for itself:
 * - **On foot.** A fix with no speed says nothing about walking and is passed over; one faster than
 *   anybody walks ([MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS]) clears the progress, so a road
 *   beside the trail confirms nothing.
 * - **After the arrival.** A fix taken before the confirmation began is passed over: a cached fix
 *   from the drive is not a step along the trail.
 * - **For a short while.** After [GIVE_UP_AFTER_MILLIS] it gives up, whatever the fixes say, and
 *   leaves nothing behind: no walk, no saved progress, no notification. The hiker who arrived to
 *   look at the view, or who lives beside the trailhead, pays at most that much GPS, once, until a
 *   fix sees them away from the trail again ([TrailArming.arrived]).
 * - **While they stay.** A fix that is sure to be well away from the line
 *   ([TrailArrivalDecision.AWAY_METERS], its whole accuracy included) gives up at once: the hiker
 *   drove past, or a coarse delivery put them at a trail they were never at. A road or a commute
 *   that crosses the line then costs a minute or two of GPS, not the whole limit.
 */
data class ArrivalConfirmation(
    val hikeId: HikeId,
    val routeDistanceMeters: Double,
    val endsApartMeters: Double,
    val routeRevision: String,
    val beganAtElapsedMillis: Long,
    val pending: PendingWalkStart? = null
) {
    val givesUpAtElapsedMillis: Long
        get() = beganAtElapsedMillis + GIVE_UP_AFTER_MILLIS

    fun hasGivenUp(nowElapsedMillis: Long): Boolean = nowElapsedMillis >= givesUpAtElapsedMillis

    /**
     * One fix, taken at [takenAtElapsedMillis], which was [atEpochMillis] on the hike clock:
     * [distanceAlongMeters] along the route where it matched, or `null` off the trail,
     * [offRouteMeters] from the line (`null` when unknown), with its [speedMps] and
     * [accuracyMeters]. [passedEnds] is set when the hiker came there past the trail's ends.
     */
    @Suppress("LongParameterList")
    fun observed(
        distanceAlongMeters: Double?,
        speedMps: Double?,
        accuracyMeters: Double,
        atEpochMillis: Long,
        takenAtElapsedMillis: Long,
        nowElapsedMillis: Long,
        offRouteMeters: Double? = null,
        passedEnds: PassedEnds? = null
    ): Step {
        val onFoot = speedMps?.takeIf { it.isFinite() && it >= 0.0 }
        val surelyAway = offRouteMeters != null &&
            accuracyMeters.isFinite() &&
            accuracyMeters >= 0.0 &&
            offRouteMeters - accuracyMeters >= TrailArrivalDecision.AWAY_METERS
        return when {
            hasGivenUp(nowElapsedMillis) -> Step.GaveUp
            takenAtElapsedMillis < beganAtElapsedMillis -> Step.Waiting(this)
            surelyAway -> Step.GaveUp
            onFoot == null -> Step.Waiting(this)
            distanceAlongMeters == null || onFoot > MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS ->
                Step.Waiting(copy(pending = null))
            else -> advanced(distanceAlongMeters, accuracyMeters, atEpochMillis, passedEnds)
        }
    }

    private fun advanced(
        distanceAlongMeters: Double,
        accuracyMeters: Double,
        atEpochMillis: Long,
        passedEnds: PassedEnds?
    ): Step {
        val next = pending?.withRecordedMatch(distanceAlongMeters, atEpochMillis, passedEnds)
            ?: PendingWalkStart.start(
                hikeId = hikeId.value,
                routeDistanceMeters = routeDistanceMeters,
                endsApartMeters = endsApartMeters,
                routeRevision = routeRevision,
                distanceMeters = distanceAlongMeters,
                atEpochMillis = atEpochMillis
            )
        return if (next.isConfirmed) {
            val record = next.confirmedRecord
            Step.Confirmed(
                record.copy(coverage = record.coverage.withRecordedMatch(distanceAlongMeters, accuracyMeters))
            )
        } else {
            Step.Waiting(copy(pending = next))
        }
    }

    /** Where one fix leaves the confirmation. */
    sealed interface Step {
        /** Still waiting for the hiker to set off; [confirmation] carries the progress so far. */
        data class Waiting(val confirmation: ArrivalConfirmation) : Step

        /** The hiker set off along the trail: start [record]'s walk. */
        data class Confirmed(val record: TrailWalkRecord) : Step

        /** The time is up, or the hiker is well away from the trail: no walk, and nothing kept. */
        data object GaveUp : Step
    }

    companion object {
        /**
         * Fifteen minutes: time to lace up at the car park and set off, short enough that a false
         * arrival costs a quarter hour of GPS once.
         */
        const val GIVE_UP_AFTER_MILLIS = 15L * 60L * 1000L

        fun begin(hikeId: HikeId, profile: RouteProfile, routeRevision: String, nowElapsedMillis: Long) =
            ArrivalConfirmation(
                hikeId = hikeId,
                routeDistanceMeters = profile.totalDistanceMeters,
                endsApartMeters = PendingWalkStart.endsApartMeters(profile),
                routeRevision = routeRevision,
                beganAtElapsedMillis = nowElapsedMillis
            )
    }
}
