package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ArrivalConfirmationTest {
    private val arrived = ArrivalConfirmation(
        hikeId = HikeId("armed-trail"),
        routeDistanceMeters = 2_000.0,
        endsApartMeters = 1_500.0,
        routeRevision = "rev1",
        beganAtElapsedMillis = BEGAN_ELAPSED
    )

    private fun ArrivalConfirmation.step(
        alongMeters: Double?,
        secondsAfter: Long,
        speedMps: Double? = WALKING_SPEED,
        takenSecondsAfter: Long = secondsAfter
    ): ArrivalConfirmation.Step = observed(
        distanceAlongMeters = alongMeters,
        speedMps = speedMps,
        accuracyMeters = 8.0,
        atEpochMillis = BEGAN + takenSecondsAfter * 1_000L,
        takenAtElapsedMillis = BEGAN_ELAPSED + takenSecondsAfter * 1_000L,
        nowElapsedMillis = BEGAN_ELAPSED + secondsAfter * 1_000L
    )

    private fun ArrivalConfirmation.Step.waiting(): ArrivalConfirmation =
        (this as ArrivalConfirmation.Step.Waiting).confirmation

    @Test
    fun settingOffAlongTheTrailInTwoStepsStartsTheWalkWhenTheHikerSetOff() {
        val atCarPark = arrived.step(alongMeters = 500.0, secondsAfter = 30).waiting()
        val firstStep = atCarPark.step(alongMeters = 560.0, secondsAfter = 90).waiting()

        val confirmed = firstStep.step(alongMeters = 620.0, secondsAfter = 150)

        assertThat(confirmed).isInstanceOf(ArrivalConfirmation.Step.Confirmed::class.java)
        val record = (confirmed as ArrivalConfirmation.Step.Confirmed).record
        assertThat(record.hikeId).isEqualTo("armed-trail")
        assertThat(record.routeRevision).isEqualTo("rev1")
        assertThat(record.startedAtEpochMillis).isEqualTo(BEGAN + 30_000L)
    }

    @Test
    fun aFixWellAwayFromTheTrailGivesUpAtOnce() {
        // Driving past: the delivery was at the line, the next GPS fix is down the road.
        val drivingAway = arrived.step(alongMeters = null, secondsAfter = 30, speedMps = 20.0)
            .waiting()
            .observed(
                distanceAlongMeters = null,
                speedMps = 22.0,
                accuracyMeters = 10.0,
                atEpochMillis = BEGAN + 60_000L,
                takenAtElapsedMillis = BEGAN_ELAPSED + 60_000L,
                nowElapsedMillis = BEGAN_ELAPSED + 61_000L,
                offRouteMeters = TrailArrivalDecision.AWAY_METERS + 11.0
            )

        assertThat(drivingAway).isEqualTo(ArrivalConfirmation.Step.GaveUp)
    }

    @Test
    fun aFixNearTheTrailOrTooCoarseToBeSureKeepsWaiting() {
        val nearby = arrived.observed(
            distanceAlongMeters = null,
            speedMps = null,
            accuracyMeters = 10.0,
            atEpochMillis = BEGAN + 60_000L,
            takenAtElapsedMillis = BEGAN_ELAPSED + 60_000L,
            nowElapsedMillis = BEGAN_ELAPSED + 61_000L,
            offRouteMeters = TrailArrivalDecision.AWAY_METERS - 50.0
        )
        val coarse = arrived.observed(
            distanceAlongMeters = null,
            speedMps = null,
            accuracyMeters = 200.0,
            atEpochMillis = BEGAN + 60_000L,
            takenAtElapsedMillis = BEGAN_ELAPSED + 60_000L,
            nowElapsedMillis = BEGAN_ELAPSED + 61_000L,
            offRouteMeters = TrailArrivalDecision.AWAY_METERS + 100.0
        )
        // A cached fix from before the arrival says nothing about where the hiker is now.
        val cached = arrived.observed(
            distanceAlongMeters = null,
            speedMps = null,
            accuracyMeters = 10.0,
            atEpochMillis = BEGAN - 60_000L,
            takenAtElapsedMillis = BEGAN_ELAPSED - 60_000L,
            nowElapsedMillis = BEGAN_ELAPSED + 1_000L,
            offRouteMeters = 5_000.0
        )

        assertThat(nearby).isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
        assertThat(coarse).isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
        assertThat(cached).isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
    }

    @Test
    fun oneJumpAlongTheTrailIsNotEnough() {
        val atCarPark = arrived.step(alongMeters = 500.0, secondsAfter = 30).waiting()

        val jumped = atCarPark.step(alongMeters = 700.0, secondsAfter = 90)

        assertThat(jumped).isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
    }

    @Test
    fun standingAtTheTrailNeverStartsAWalkAndGivesUpAfterTheTimeLimit() {
        var confirmation = arrived
        // A fix a minute, wobbling around the car park, for the whole limit.
        for (minute in 1 until ArrivalConfirmation.GIVE_UP_AFTER_MILLIS / 60_000L) {
            val wobble = if (minute % 2 == 0L) 12.0 else -12.0
            confirmation = confirmation.step(alongMeters = 500.0 + wobble, secondsAfter = minute * 60).waiting()
        }

        val atLimit = confirmation.step(
            alongMeters = 500.0,
            secondsAfter =
            ArrivalConfirmation.GIVE_UP_AFTER_MILLIS / 1_000L
        )

        assertThat(atLimit).isEqualTo(ArrivalConfirmation.Step.GaveUp)
    }

    @Test
    fun itGivesUpAfterFifteenMinutes() {
        assertThat(ArrivalConfirmation.GIVE_UP_AFTER_MILLIS).isEqualTo(15L * 60L * 1_000L)
        assertThat(arrived.hasGivenUp(BEGAN_ELAPSED + ArrivalConfirmation.GIVE_UP_AFTER_MILLIS - 1L)).isFalse()
        assertThat(arrived.hasGivenUp(arrived.givesUpAtElapsedMillis)).isTrue()
    }

    @Test
    fun fixesWithNoSpeedAreNoEvidenceOfWalking() {
        var confirmation = arrived
        listOf(500.0, 560.0, 620.0, 680.0).forEachIndexed { index, along ->
            val step = confirmation.step(alongMeters = along, secondsAfter = 30L + index * 60L, speedMps = null)
            assertThat(step).isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
            confirmation = step.waiting()
        }

        assertThat(confirmation.pending).isNull()
    }

    @Test
    fun aCarAlongARoadBesideTheTrailConfirmsNothing() {
        val atCarPark = arrived.step(alongMeters = 500.0, secondsAfter = 30).waiting()
        val driving = atCarPark.step(alongMeters = 900.0, secondsAfter = 50, speedMps = 14.0).waiting()

        assertThat(driving.pending).isNull()
        // The next fix on foot starts counting afresh, from where it is.
        val walking = driving.step(alongMeters = 1_300.0, secondsAfter = 110).waiting()
        assertThat(walking.step(alongMeters = 1_330.0, secondsAfter = 170))
            .isInstanceOf(ArrivalConfirmation.Step.Waiting::class.java)
    }

    @Test
    fun leavingTheTrailForgetsTheProgress() {
        val atCarPark = arrived.step(alongMeters = 500.0, secondsAfter = 30).waiting()
        val firstStep = atCarPark.step(alongMeters = 560.0, secondsAfter = 90).waiting()

        val offTrail = firstStep.step(alongMeters = null, secondsAfter = 150).waiting()

        assertThat(offTrail.pending).isNull()
    }

    @Test
    fun aFixTakenBeforeTheArrivalIsNoStep() {
        val cached = arrived.step(alongMeters = 500.0, secondsAfter = 30, takenSecondsAfter = -120).waiting()

        assertThat(cached).isEqualTo(arrived)
    }

    private companion object {
        const val BEGAN = 1_800_000_000_000L
        const val BEGAN_ELAPSED = 90_000_000L
        const val WALKING_SPEED = 1.3
    }
}
