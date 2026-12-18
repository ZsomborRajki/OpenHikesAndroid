package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailArrivalDecisionTest {
    private val hike = Hike(
        id = HikeId("armed-trail"),
        title = "Riverside Loop",
        distanceMeters = 1_000.0,
        dateEpochMillis = 0L,
        route = (0..9).map { RouteCoordinate(latitude = 47.0 + it * 0.001, longitude = 11.0) }
    )
    private val armedAtTrail = requireNotNull(ArmedTrail.of(hike, nowEpochMillis = 0L))

    /** Armed, and seen away from the trail since: being at the line now is an arrival. */
    private val armed = armedAtTrail.copy(seenAway = true)

    /** About 75 m east of the line's fourth point: at the trail. */
    private val atTrail = fix(latitude = 47.003, longitude = 11.001)

    /** About 760 m east of the line: not at the trail. */
    private val awayFromTrail = fix(latitude = 47.003, longitude = 11.01)

    private fun fix(
        latitude: Double,
        longitude: Double,
        ageMillis: Long = 10_000L,
        accuracyMeters: Double = 20.0,
        speedMps: Double? = 1.2
    ) = LocationFix(
        latitude = latitude,
        longitude = longitude,
        timestampEpochMillis = NOW - ageMillis,
        horizontalAccuracyMeters = accuracyMeters,
        speedMps = speedMps
    )

    private fun decision(
        fix: LocationFix = atTrail,
        isSwitchOn: Boolean = true,
        access: BackgroundLocationAccess = BackgroundLocationAccess.ALL_THE_TIME,
        armedTrail: ArmedTrail? = armed,
        isRecording: Boolean = false,
        walkedHikeId: HikeId? = null,
        hikeState: ArmedHikeState? = ArmedHikeState.of(hike)
    ) = TrailArrivalDecision(
        isSwitchOn = isSwitchOn,
        access = access,
        armed = armedTrail,
        fix = fix,
        nowEpochMillis = NOW,
        isRecording = isRecording,
        walkedHikeId = walkedHikeId,
        hike = hikeState
    )

    @Test
    fun arrivingAtTheArmedTrailOnlyStartsConfirmingThatTheHikerSetsOff() {
        assertThat(decision().outcome).isEqualTo(TrailArrivalOutcome.ConfirmArrival(hike.id))
    }

    @Test
    fun arrivingAtTheTrailsStartCountsAsArriving() {
        val atStart = fix(latitude = 46.9995, longitude = 11.0)

        assertThat(decision(fix = atStart).outcome).isEqualTo(TrailArrivalOutcome.ConfirmArrival(hike.id))
    }

    @Test
    fun aTrailArmedWhereTheHikerStandsIsNoArrivalUntilTheyHaveBeenAway() {
        // The hike a recording just saved, or a walked trail reopened at the car park: armed at the line.
        assertThat(decision(armedTrail = armedAtTrail, hikeState = null).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_SEEN_AWAY))
    }

    @Test
    fun aFixWellAwayFromTheTrailIsRememberedAsAway() {
        assertThat(decision(fix = awayFromTrail, armedTrail = armedAtTrail, hikeState = null).outcome)
            .isEqualTo(TrailArrivalOutcome.SeenAway)
    }

    @Test
    fun aCoarseFixCountsAsAwayOnlyWhenItsWholeAccuracyIsFarFromTheTrail() {
        // About 7.6 km from the line, give or take 1.5 km: surely away, though too coarse to place an arrival.
        val farCellFix = fix(latitude = 47.003, longitude = 11.1, accuracyMeters = 1_500.0, speedMps = null)
        // About 760 m away, give or take 1.5 km: it could be at the trail.
        val nearCellFix = fix(latitude = 47.003, longitude = 11.01, accuracyMeters = 1_500.0, speedMps = null)

        assertThat(decision(fix = farCellFix, armedTrail = armedAtTrail).outcome)
            .isEqualTo(TrailArrivalOutcome.SeenAway)
        assertThat(decision(fix = nearCellFix, armedTrail = armedAtTrail).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.UNUSABLE_FIX))
    }

    @Test
    fun aFixJustOutsideTheFenceIsNeitherAnArrivalNorAway() {
        // About 230 m east of the line: past the 150 m fence, short of the 300 m that shows the hiker left.
        val atTheEdge = fix(latitude = 47.003, longitude = 11.003)

        assertThat(decision(fix = atTheEdge, armedTrail = armedAtTrail).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_AT_TRAIL))
    }

    @Test
    fun aFixWithNoSpeedAtTheLineStartsNoWalkOnlyAConfirmation() {
        val wifiFix = fix(latitude = 47.003, longitude = 11.001, accuracyMeters = 60.0, speedMps = null)

        assertThat(decision(fix = wifiFix).outcome).isEqualTo(TrailArrivalOutcome.ConfirmArrival(hike.id))
    }

    @Test
    fun atTheLineTheHikeIsReadBeforeAnythingStarts() {
        assertThat(decision(hikeState = null).outcome).isEqualTo(TrailArrivalOutcome.ReadHike)
    }

    @Test
    fun aFixAwayFromTheTrailKeepsWatchingWithoutReadingTheHike() {
        assertThat(decision(fix = awayFromTrail, hikeState = null).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_AT_TRAIL))
    }

    @Test
    fun withTheSwitchOffADeliveryStillInFlightStandsDown() {
        assertThat(decision(isSwitchOn = false).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.SWITCH_OFF))
    }

    @Test
    fun withNothingArmedADeliveryStandsDown() {
        assertThat(decision(armedTrail = null).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.NOTHING_ARMED))
    }

    @Test
    fun locationAllTheTimeDeclinedSuspendsWatchingButKeepsTheTrail() {
        assertThat(decision(access = BackgroundLocationAccess.WHILE_IN_USE).outcome)
            .isEqualTo(TrailArrivalOutcome.Suspend)
        assertThat(decision(access = BackgroundLocationAccess.NONE).outcome)
            .isEqualTo(TrailArrivalOutcome.Suspend)
    }

    @Test
    fun notificationsTurnedOffSuspendWatchingButKeepTheTrail() {
        val outcome = TrailArrivalDecision(
            isSwitchOn = true,
            access = BackgroundLocationAccess.ALL_THE_TIME,
            armed = armed,
            fix = atTrail,
            nowEpochMillis = NOW,
            allowances = BackgroundAllowances(notifications = false, batteryUnrestricted = true)
        ).outcome

        assertThat(outcome).isEqualTo(TrailArrivalOutcome.Suspend)
    }

    @Test
    fun accessLoweredToApproximateLaterSuspendsWatching() {
        assertThat(decision(access = BackgroundLocationAccess.ALL_THE_TIME_APPROXIMATE).outcome)
            .isEqualTo(TrailArrivalOutcome.Suspend)
    }

    @Test
    fun aStaleOrCoarseFixStartsNothing() {
        val stale = fix(latitude = 47.003, longitude = 11.001, ageMillis = 10 * 60_000L)
        val coarse = fix(latitude = 47.003, longitude = 11.001, accuracyMeters = 1_500.0)

        assertThat(decision(fix = stale).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.UNUSABLE_FIX))
        assertThat(decision(fix = coarse).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.UNUSABLE_FIX))
    }

    @Test
    fun drivingAcrossTheTrailIsNoArrival() {
        val driving = fix(latitude = 47.003, longitude = 11.001, speedMps = 22.0)

        assertThat(decision(fix = driving).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.MOVING_TOO_FAST))
    }

    @Test
    fun arrivingWhileARecordingRunsStartsNoWalkAndSpendsTheArming() {
        assertThat(decision(isRecording = true).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.RECORDING))
    }

    @Test
    fun aRecordingElsewhereLeavesTheArmingAlone() {
        assertThat(decision(fix = awayFromTrail, isRecording = true).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.NOT_AT_TRAIL))
    }

    @Test
    fun arrivingTwiceStartsOneWalk() {
        assertThat(decision(walkedHikeId = hike.id).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.ARMED_TRAIL_WALKED))
    }

    @Test
    fun aWalkAlongAnotherTrailKeepsTheArmingForLater() {
        assertThat(decision(walkedHikeId = HikeId("another-trail")).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.WALK_UNDER_WAY))
    }

    @Test
    fun aHikeDeletedWhileArmedStandsDown() {
        assertThat(decision(hikeState = ArmedHikeState.GONE).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.HIKE_GONE))
    }

    @Test
    fun followThisTrailTurnedOffStandsDown() {
        val followOff = ArmedHikeState.of(hike.copy(autoFollowEnabled = false))

        assertThat(decision(hikeState = followOff).outcome)
            .isEqualTo(TrailArrivalOutcome.StandDown(TrailArrivalReason.FOLLOW_OFF))
    }

    @Test
    fun aLineEditedSinceArmingIsNotWalkedOnTheOldFence() {
        val edited = hike.copy(route = hike.route.map { it.copy(longitude = it.longitude + 0.0005) })

        assertThat(decision(hikeState = ArmedHikeState.of(edited)).outcome)
            .isEqualTo(TrailArrivalOutcome.KeepWatching(TrailArrivalReason.LINE_CHANGED))
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
