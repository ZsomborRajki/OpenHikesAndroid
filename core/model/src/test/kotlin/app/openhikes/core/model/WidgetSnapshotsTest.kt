package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WidgetSnapshotsTest {
    private fun trailSnapshot(
        total: Double = 10_000.0,
        along: Double? = null,
        walk: SharedTrailSnapshot.Walk? = null
    ): SharedTrailSnapshot = SharedTrailSnapshot(
        hikeId = HikeId("thumsee"),
        title = "Thumsee Loop",
        tintHex = "#34C759FF",
        totalDistanceMeters = total,
        polyline = listOf(
            GeoCoordinate(47.63, 12.86),
            GeoCoordinate(47.64, 12.87)
        ),
        elevationLowMeters = 600.0,
        elevationHighMeters = 900.0,
        elevationGainMeters = 420.0,
        elevationLossMeters = 410.0,
        liveFix = along?.let { distance ->
            SharedTrailSnapshot.LiveFix(
                coordinate = GeoCoordinate(47.635, 12.865),
                distanceAlongRouteMeters = distance,
                offRouteMeters = 4.0,
                timestampEpochMillis = 1_750_000_000_000L,
                elevationMeters = 720.0
            )
        },
        walk = walk,
        updatedAtEpochMillis = 1_750_000_000_000L
    )

    @Test
    fun progressClampsWithinUnitRangeAndAvoidsZeroLengthNan() {
        val partial = trailSnapshot(total = 10_000.0, along = 2_500.0)
        assertThat(partial.fractionComplete).isWithin(1e-6).of(0.25)
        assertThat(partial.remainingDistanceMeters).isWithin(1e-6).of(7_500.0)

        val overshoot = trailSnapshot(total = 10_000.0, along = 11_000.0)
        assertThat(overshoot.fractionComplete).isEqualTo(1.0)
        assertThat(overshoot.remainingDistanceMeters).isEqualTo(0.0)

        val negative = trailSnapshot(total = 10_000.0, along = -50.0)
        assertThat(negative.fractionComplete).isEqualTo(0.0)

        val zeroLength = trailSnapshot(total = 0.0, along = 0.0)
        assertThat(zeroLength.fractionComplete).isNull()
        assertThat(zeroLength.progressFraction).isNull()
    }

    @Test
    fun activeWalkCoverageAndDirectedMetersLeftOverridePlainPosition() {
        val walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.5,
            furthestDistanceMeters = 8_000.0,
            activeSeconds = 1_800.0,
            startedAtEpochMillis = 1_750_000_000_000L,
            metersLeft = 6_200.0
        )
        val snapshot = trailSnapshot(total = 10_000.0, along = 6_200.0, walk = walk)

        assertThat(snapshot.progressFraction).isWithin(1e-6).of(0.5)
        assertThat(snapshot.fractionComplete).isWithin(1e-6).of(0.62)
        assertThat(snapshot.remainingDistanceMeters).isWithin(1e-6).of(6_200.0)
    }

    @Test
    fun weatherReadingRejectsNonFiniteAndEnforcesThreeHourExpiry() {
        assertThat(
            SharedWeatherReading.create(Double.NaN, 1_750_000_000_000L, SharedWeatherReading.Subject.Hiker)
        ).isNull()
        assertThat(
            SharedWeatherReading.create(
                Double.POSITIVE_INFINITY,
                1_750_000_000_000L,
                SharedWeatherReading.Subject.Hiker
            )
        ).isNull()

        val capturedAt = 1_750_000_000_000L
        val reading = checkNotNull(
            SharedWeatherReading.create(
                temperatureCelsius = 14.5,
                capturedAtEpochMillis = capturedAt,
                subject = SharedWeatherReading.Subject.Trail(HikeId("h1"))
            )
        )

        assertThat(reading.ageMillis(capturedAt - 5_000L)).isEqualTo(0L)
        assertThat(reading.isExpired(capturedAt + SharedWeatherReading.MAXIMUM_AGE_MILLIS - 1L)).isFalse()
        assertThat(reading.isExpired(capturedAt + SharedWeatherReading.MAXIMUM_AGE_MILLIS)).isTrue()
        assertThat(reading.isAboutTrail(HikeId("h1"))).isTrue()
        assertThat(reading.isAboutTrail(HikeId("h2"))).isFalse()
        assertThat(reading.isAboutHiker).isFalse()
    }

    @Test
    fun badgeStateLoadingDoesNotPublishToWidgetWhileUnavailableClears() {
        val subject = WeatherSubject.Trail(GeoCoordinate(47.63, 12.86), HikeId("h1"), "Thumsee")
        assertThat(WeatherBadgeState.Loading(subject).publishesToWidget).isFalse()
        assertThat(WeatherBadgeState.Unavailable(subject).publishesToWidget).isTrue()
        assertThat(WeatherBadgeState.Unavailable(subject).toSharedWeatherReading()).isNull()
        assertThat(WeatherBadgeState.Idle.publishesToWidget).isTrue()
        assertThat(WeatherBadgeState.Idle.toSharedWeatherReading()).isNull()
    }
}
