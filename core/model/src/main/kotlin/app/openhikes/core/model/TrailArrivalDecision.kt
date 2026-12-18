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

    /** At the line, but not seen away from it since it was armed or last arrived at. */
    NOT_SEEN_AWAY,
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
    /**
     * The hiker arrived at the armed trail: watch, in the location foreground service, for them
     * to set off along it ([ArrivalConfirmation]). Never a walk by itself.
     */
    data class ConfirmArrival(val hikeId: HikeId) : TrailArrivalOutcome

    /** The fix placed the hiker away from the armed trail: remember it, and keep watching. */
    data object SeenAway : TrailArrivalOutcome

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
 * 2. Location no longer allowed all the time and precisely, or notifications off: keep the
 *    arming, stop watching. The hiker may give it back, and the trail they chose should still be
 *    the one armed then. A walk started unseen with the app closed is one the hiker can't stop.
 * 3. A fresh fix that is sure to be well away from the line ([AWAY_METERS], its whole accuracy
 *    included, so a coarse cell fix counts when it is far enough): the hiker has been away, and
 *    the next time they are at the line they arrived ([TrailArming.seenAway]).
 * 4. A fix too old, too coarse, or not at the line: keep watching. So is one at the line while the
 *    hiker has not been seen away since the trail was armed or last arrived at: they were already
 *    there (the hike a recording just saved, a walked trail reopened at the car park, a trailhead
 *    beside home). And one moving faster than anybody on foot
 *    ([MovementThresholds.MAXIMUM_ON_FOOT_SPEED_MPS]): a road that crosses the trail is not an
 *    arrival. A fix with no speed is let through here, as most background fixes have none, because
 *    it starts no walk: only a confirmation on GPS that sees the hiker set off does.
 * 5. A recording running: stand down. A recording outranks following on every surface, and a
 *    hiker recording at the trail has chosen how to keep this outing.
 * 6. A walk under way: along the armed trail, the arming is spent (the second of two arrivals);
 *    along another, keep watching, one walk at a time.
 * 7. Only now is the hike read ([ReadHike]): deleted, or *Follow This Trail* off, stand down; its
 *    line edited since it was armed, keep watching while the fence is drawn again.
 * 8. Otherwise, start confirming the arrival ([ConfirmArrival]).
 *
 * @property allowances what else Android allows OpenHikes now; only notifications matter here.
 * @property walkedHikeId the trail a walk is under way along, if any.
 * @property hike what the library says about the armed hike, `null` until it has been read.
 */
data class TrailArrivalDecision(
    val isSwitchOn: Boolean,
    val access: BackgroundLocationAccess,
    val armed: ArmedTrail?,
    val fix: LocationFix,
    val nowEpochMillis: Long,
    val allowances: BackgroundAllowances = BackgroundAllowances.ALL,
    val isRecording: Boolean = false,
    val walkedHikeId: HikeId? = null,
    val hike: ArmedHikeState? = null
) {
    val outcome: TrailArrivalOutcome
        get() = armingOutcome() ?: awayOutcome() ?: fixOutcome() ?: activityOutcome() ?: hikeOutcome()

    private fun armingOutcome(): TrailArrivalOutcome? = when {
        !isSwitchOn -> TrailArrivalOutcome.StandDown(TrailArrivalReason.SWITCH_OFF)
        armed == null -> TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED)
        !access.canWatch || !allowances.notifications -> TrailArrivalOutcome.Suspend
        else -> null
    }

    private fun awayOutcome(): TrailArrivalOutcome? {
        val armedTrail = armed ?: return null
        val fresh = LocationFixPolicy.accepts(
            fix = fix,
            maximumAgeSeconds = LocationFixPolicy.BACKGROUND_MAXIMUM_AGE_SECONDS,
            nowEpochMillis = nowEpochMillis
        )
        val accuracy = fix.horizontalAccuracyMeters
        val surelyAway = fresh &&
            accuracy.isFinite() &&
            accuracy >= 0.0 &&
            armedTrail.fence.distanceMeters(fix.coordinate) - accuracy >= AWAY_METERS
        return when {
            !surelyAway -> null
            armedTrail.seenAway -> TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_AT_TRAIL)
            else -> TrailArrivalOutcome.SeenAway
        }
    }

    private fun fixOutcome(): TrailArrivalOutcome? {
        val armedTrail = armed ?: return TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED)
        val fence = armedTrail.fence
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
            !armedTrail.seenAway -> TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_SEEN_AWAY)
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
            else -> TrailArrivalOutcome.ConfirmArrival(armedTrail.hikeId)
        }
    }

    companion object {
        /**
         * The widest fix an arrival is judged from: a city block. A network fix kilometers wide
         * cannot say which side of the valley the hiker is on.
         */
        const val MAXIMUM_ACCURACY_METERS = 100.0

        /**
         * How far from the line, beyond its whole accuracy, a fix must be to show the hiker was
         * away: twice the arrival distance, so a fix wobbling at the fence's edge is neither.
         */
        const val AWAY_METERS = 2.0 * TrailArrivalFence.ARRIVAL_METERS
    }
}
