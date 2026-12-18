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
    private val armed = requireNotNull(ArmedTrail.of(hike, nowEpochMillis = 0L))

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
    fun arrivingAtTheArmedTrailStartsItsWalk() {
        assertThat(decision().outcome).isEqualTo(TrailArrivalOutcome.StartWalk(hike.id))
    }

    @Test
    fun arrivingAtTheTrailsStartCountsAsArriving() {
        val atStart = fix(latitude = 46.9995, longitude = 11.0)

        assertThat(decision(fix = atStart).outcome).isEqualTo(TrailArrivalOutcome.StartWalk(hike.id))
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
