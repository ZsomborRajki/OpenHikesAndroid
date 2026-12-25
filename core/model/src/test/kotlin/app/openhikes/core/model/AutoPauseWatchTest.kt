package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutoPauseWatchTest {
    private val baseMillis = 1_767_225_600_000L

    private fun stopAtBase(watch: AutoPauseWatch) {
        val place = AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0)
        watch.observe(place.copy(timestampEpochMillis = baseMillis - 300_000L))
        watch.observe(place)
        assertThat(watch.isStopped).isTrue()
    }

    @Test
    fun detectsStopAfterContainmentAndDepartsFromFirstOutboundFix() {
        val policy = AutoPausePolicy.Standard.copy(minimumStopSeconds = 120.0)
        val watch = AutoPauseWatch(policy)

        val anchor = AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0)
        assertThat(watch.observe(anchor)).isNull()
        assertThat(watch.decisionEpochMillis).isEqualTo(baseMillis + 120_000L)

        // Wander inside 30 m stop radius for 120 s
        val wander = AutoPauseWatch.Fix(47.71855, 12.83175, baseMillis + 60_000L, 5.0)
        assertThat(watch.observe(wander)).isNull()

        val stopConfirm = AutoPauseWatch.Fix(47.71852, 12.83172, baseMillis + 120_000L, 5.0)
        val stopped = watch.observe(stopConfirm)
        assertThat(stopped).isEqualTo(AutoPauseWatch.Event.Stopped(sinceEpochMillis = baseMillis))
        assertThat(watch.isStopped).isTrue()

        // Stepping outward: first outbound fix inside circle, next outside circle departs from first outbound fix
        val firstOutbound = AutoPauseWatch.Fix(47.71868, 12.83170, baseMillis + 150_000L, 5.0)
        assertThat(watch.observe(firstOutbound)).isNull()
        assertThat(watch.isStopped).isTrue()

        val outside = AutoPauseWatch.Fix(47.71910, 12.83170, baseMillis + 160_000L, 5.0)
        val departed = watch.observe(outside)
        assertThat(departed).isEqualTo(AutoPauseWatch.Event.Departed(sinceEpochMillis = baseMillis + 150_000L))
        assertThat(watch.isStopped).isFalse()
    }

    @Test
    fun silentStopTriggersOnTickOnlyWhenSettledOrStationaryWithoutMotionMovement() {
        val watch = AutoPauseWatch(AutoPausePolicy.Standard)
        val anchor = AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0)
        watch.observe(anchor)
        // Settled fix at 35s within 15m marks candidate as settled
        watch.observe(AutoPauseWatch.Fix(47.71852, 12.83170, baseMillis + 35_000L, 5.0))

        val premature = watch.tick(baseMillis + 299_000L, AutoPauseWatch.Motion.STATIONARY)
        assertThat(premature).isNull()

        val stopped = watch.tick(baseMillis + 300_000L, AutoPauseWatch.Motion.STATIONARY)
        assertThat(stopped).isEqualTo(AutoPauseWatch.Event.Stopped(sinceEpochMillis = baseMillis))

        // Walking silence (motion ON_FOOT during silence) refuses tick stop
        val tunnelWatch = AutoPauseWatch(AutoPausePolicy.Standard)
        tunnelWatch.observe(anchor)
        tunnelWatch.observe(AutoPauseWatch.Fix(47.71852, 12.83170, baseMillis + 35_000L, 5.0))
        assertThat(tunnelWatch.tick(baseMillis + 100_000L, AutoPauseWatch.Motion.ON_FOOT)).isNull()
        assertThat(tunnelWatch.tick(baseMillis + 310_000L, AutoPauseWatch.Motion.STATIONARY)).isNull()
    }

    @Test
    fun climbBreaksContainmentAndCarriedMovesStopPlaceWithoutDeparting() {
        val watch = AutoPauseWatch(AutoPausePolicy.Standard.copy(minimumStopSeconds = 60.0))
        watch.observe(AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0, elevationMeters = 500.0))
        // Climbing > 10 m vertically resets candidate anchor even if horizontal coords stay close
        watch.observe(AutoPauseWatch.Fix(47.71851, 12.83170, baseMillis + 65_000L, 5.0, elevationMeters = 515.0))
        assertThat(watch.isStopped).isFalse()

        val stoppedWatch = AutoPauseWatch(AutoPausePolicy.Standard.copy(minimumStopSeconds = 10.0))
        stopAtBase(stoppedWatch)
        // Carried in a car 200 m north moves stop place rather than resuming on foot
        val busMove = AutoPauseWatch.Fix(
            latitude = 47.72050,
            longitude = 12.83170,
            timestampEpochMillis = baseMillis + 20_000L,
            horizontalAccuracyMeters = 5.0,
            speedMps = 15.0,
            motion = AutoPauseWatch.Motion.CARRIED
        )
        assertThat(stoppedWatch.observe(busMove)).isNull()
        assertThat(stoppedWatch.isStopped).isTrue()

        // Walking 50 m away from new bus drop-off resumes
        val walkOff = AutoPauseWatch.Fix(
            latitude = 47.72120,
            longitude = 12.83170,
            timestampEpochMillis = baseMillis + 35_000L,
            horizontalAccuracyMeters = 5.0,
            speedMps = 1.4,
            motion = AutoPauseWatch.Motion.ON_FOOT
        )
        assertThat(stoppedWatch.observe(walkOff))
            .isEqualTo(AutoPauseWatch.Event.Departed(sinceEpochMillis = baseMillis + 35_000L))
    }

    @Test
    fun aStillRunThatMotionStopsConfirmingCannotCallASilenceAStop() {
        val watch = AutoPauseWatch(AutoPausePolicy.Standard)
        // Standing at the trailhead with GPS, the phone still.
        watch.observe(
            AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0, motion = AutoPauseWatch.Motion.STATIONARY)
        )
        // Rolling off without a counted step: the evidence can no longer vouch for stillness.
        val rolling = AutoPauseWatch.Fix(
            47.71890,
            12.83170,
            baseMillis + 40_000L,
            5.0,
            speedMps = 1.4,
            motion = AutoPauseWatch.Motion.UNKNOWN
        )
        watch.observe(rolling)
        // GPS goes quiet; later the evidence calls the phone still again on a smooth stretch.
        assertThat(watch.tick(baseMillis + 340_000L, AutoPauseWatch.Motion.UNKNOWN)).isNull()
        assertThat(watch.tick(baseMillis + 345_000L, AutoPauseWatch.Motion.STATIONARY)).isNull()
    }

    @Test
    fun movementTheSensorsCannotNameEndsStillnessButLeavesARideToSpeed() {
        val watch = AutoPauseWatch(AutoPausePolicy.Standard)
        watch.observe(
            AutoPauseWatch.Fix(47.71850, 12.83170, baseMillis, 5.0, motion = AutoPauseWatch.Motion.STATIONARY)
        )
        assertThat(watch.tick(baseMillis + 20_000L, AutoPauseWatch.Motion.MOVING)).isNull()
        assertThat(watch.tick(baseMillis + 300_000L, AutoPauseWatch.Motion.STATIONARY)).isNull()

        // Auto-paused, a hiker rolling away at walking pace leaves the stop as they would on GPS alone.
        val stopped = AutoPauseWatch(AutoPausePolicy.Standard)
        stopAtBase(stopped)
        val rollingAway = (1..6).map { step ->
            AutoPauseWatch.Fix(
                latitude = 47.71850 + step * 0.0001,
                longitude = 12.83170,
                timestampEpochMillis = baseMillis + step * 8_000L,
                horizontalAccuracyMeters = 5.0,
                speedMps = 1.4,
                motion = AutoPauseWatch.Motion.MOVING
            )
        }
        assertThat(rollingAway.firstNotNullOfOrNull { stopped.observe(it) })
            .isInstanceOf(AutoPauseWatch.Event.Departed::class.java)
    }

    @Test
    fun aFixFasterThanWalkingIsCarriedWhateverMotionSays() {
        val watch = AutoPauseWatch(AutoPausePolicy.Standard)
        stopAtBase(watch)
        // A car pulls away and the sensors, quiet, still call the phone still.
        val drive = (1..12).map { step ->
            AutoPauseWatch.Fix(
                latitude = 47.71850 + step * 0.00068,
                longitude = 12.83170,
                timestampEpochMillis = baseMillis + step * 5_000L,
                horizontalAccuracyMeters = 5.0,
                speedMps = 15.0,
                motion = AutoPauseWatch.Motion.STATIONARY
            )
        }

        assertThat(drive.mapNotNull { watch.observe(it) }).isEmpty()
        assertThat(watch.isStopped).isTrue()
    }
}
