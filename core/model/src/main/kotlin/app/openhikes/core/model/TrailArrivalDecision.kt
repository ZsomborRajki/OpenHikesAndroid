package app.openhikes.core.model

/**
 * What the library says about the armed hike, read only once a fix lands at its line.
 *
 * @property routeRevision the hike's line now, as `TrailWalkRecord.routeRevision` names it.
 */
data class ArmedHikeState(
    val exists: Boolean,
    val followsTrail: Boolean = false,
    val isRecording: Boolean = false,
    val routeRevision: String? = null
) {
    companion object {
        val GONE = ArmedHikeState(exists = false)

        fun of(hike: Hike?): ArmedHikeState = if (hike == null) {
            GONE
        } else {
            ArmedHikeState(
                exists = true,
                followsTrail = hike.autoFollowEnabled,
                isRecording = hike.isRecording,
                routeRevision = TrailWalkRecord.routeRevision(hike.route)
            )
        }
    }
}

/** Why a background fix started no walk. */
enum class TrailArrivalReason {
    SWITCH_OFF,
    NOTHING_ARMED,
    NEEDS_ACCESS,
    UNUSABLE_FIX,
    NOT_AT_TRAIL,
    MOVING_TOO_FAST,
    RECORDING,
    WALK_UNDER_WAY,
    ARMED_TRAIL_WALKED,
    HIKE_GONE,
    FOLLOW_OFF,
    LINE_CHANGED
}

/** What one background fix comes to. */
sealed interface TrailArrivalOutcome {
    /** The hiker is at the armed trail: start following it, in the location foreground service. */
    data class StartWalk(val hikeId: HikeId) : TrailArrivalOutcome

    /** The fix is at the line: read the armed hike from the library before deciding. */
    data object ReadHike : TrailArrivalOutcome

    /** Nothing to start from this fix; keep the arming and keep watching. */
    data class KeepWatching(val reason: TrailArrivalReason) : TrailArrivalOutcome

    /** The arming is over: forget the armed trail and stop watching. */
    data class StandDown(val reason: TrailArrivalReason) : TrailArrivalOutcome

    /** Keep the arming but stop watching: Android no longer allows it. */
    data object Suspend : TrailArrivalOutcome
}

/**
 * When a location delivered while OpenHikes is closed starts a walk along the armed trail, as a
 * value: every input is a field, and [outcome] is read off them.
 *
 * ## In order
 *
 * 1. The switch off, or nothing armed: stand down. A delivery can still be in flight after the
 *    hiker turned the switch off; it must start nothing and leave nothing registered.
 * 2. Location no longer allowed all the time and precisely: keep the arming, stop watching. The
 *    hiker may give it back, and the trail they chose should still be the one armed then.
 * 3. A fix too old, too coarse, or not at the line: keep watching. So is one moving faster than
 *    anybody on foot ([MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS]): a road that crosses the
 *    trail is not an arrival.
 * 4. A recording running: stand down. A recording outranks following on every surface, and a
 *    hiker recording at the trail has chosen how to keep this outing.
 * 5. A walk under way: along the armed trail, the arming is spent (the second of two arrivals);
 *    along another, keep watching, one walk at a time.
 * 6. Only now is the hike read ([ReadHike]): deleted, or *Follow This Trail* off, stand down; its
 *    line edited since it was armed, keep watching while the fence is drawn again.
 * 7. Otherwise, start the walk.
 *
 * @property walkedHikeId the trail a walk is under way along, if any.
 * @property hike what the library says about the armed hike, `null` until it has been read.
 */
data class TrailArrivalDecision(
    val isSwitchOn: Boolean,
    val access: BackgroundLocationAccess,
    val armed: ArmedTrail?,
    val fix: LocationFix,
    val nowEpochMillis: Long,
    val isRecording: Boolean = false,
    val walkedHikeId: HikeId? = null,
    val hike: ArmedHikeState? = null
) {
    val outcome: TrailArrivalOutcome
        get() = armingOutcome() ?: fixOutcome() ?: activityOutcome() ?: hikeOutcome()

    private fun armingOutcome(): TrailArrivalOutcome? = when {
        !isSwitchOn -> TrailArrivalOutcome.StandDown(TrailArrivalReason.SWITCH_OFF)
        armed == null -> TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED)
        !access.canWatch -> TrailArrivalOutcome.Suspend
        else -> null
    }

    private fun fixOutcome(): TrailArrivalOutcome? {
        val fence = armed?.fence ?: return TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED)
        val usable = LocationFixPolicy.accepts(
            fix = fix,
            maximumAgeSeconds = LocationFixPolicy.BACKGROUND_MAXIMUM_AGE_SECONDS,
            maximumHorizontalAccuracyMeters = MAXIMUM_ACCURACY_METERS,
            nowEpochMillis = nowEpochMillis
        )
        val speed = fix.speedMps
        return when {
            !usable -> TrailArrivalOutcome.KeepWatching(TrailArrivalReason.UNUSABLE_FIX)
            !fence.reaches(fix.coordinate) -> TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_AT_TRAIL)
            speed != null && speed.isFinite() && speed > MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS ->
                TrailArrivalOutcome.KeepWatching(TrailArrivalReason.MOVING_TOO_FAST)
            else -> null
        }
    }

    private fun activityOutcome(): TrailArrivalOutcome? = when {
        isRecording -> TrailArrivalOutcome.StandDown(TrailArrivalReason.RECORDING)
        walkedHikeId == null -> null
        walkedHikeId == armed?.hikeId -> TrailArrivalOutcome.StandDown(TrailArrivalReason.ARMED_TRAIL_WALKED)
        else -> TrailArrivalOutcome.KeepWatching(TrailArrivalReason.WALK_UNDER_WAY)
    }

    private fun hikeOutcome(): TrailArrivalOutcome {
        val state = hike
        val armedTrail = armed
        return when {
            state == null -> TrailArrivalOutcome.ReadHike
            armedTrail == null -> TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED)
            !state.exists -> TrailArrivalOutcome.StandDown(TrailArrivalReason.HIKE_GONE)
            !state.followsTrail || state.isRecording -> TrailArrivalOutcome.StandDown(TrailArrivalReason.FOLLOW_OFF)
            state.routeRevision != armedTrail.routeRevision ->
                TrailArrivalOutcome.KeepWatching(TrailArrivalReason.LINE_CHANGED)
            else -> TrailArrivalOutcome.StartWalk(armedTrail.hikeId)
        }
    }

    companion object {
        /**
         * The widest fix an arrival is judged from: a city block. A network fix kilometers wide
         * cannot say which side of the valley the hiker is on.
         */
        const val MAXIMUM_ACCURACY_METERS = 100.0
    }
}
