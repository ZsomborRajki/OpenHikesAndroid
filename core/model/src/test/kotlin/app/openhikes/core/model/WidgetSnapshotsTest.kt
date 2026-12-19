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
    fun aRouteWhoseEveryHeightIsZeroHasHeightsThatStandForNoneButACoastWalkKeepsItsOwn() {
        // A source that wrote zero for "no altitude" at every fix: an emulator, a mock location app.
        assertThat(trailSnapshot().copy(elevationLowMeters = 0.0, elevationHighMeters = 0.0).hasPlaceholderHeights)
            .isTrue()
        assertThat(trailSnapshot().copy(elevationLowMeters = -0.0, elevationHighMeters = 0.0).hasPlaceholderHeights)
            .isTrue()
        assertThat(trailSnapshot().copy(elevationLowMeters = null, elevationHighMeters = 0.0).hasPlaceholderHeights)
            .isTrue()
        // A walk along a real coast: GPS and barometer heights wander around zero, never all exactly on it.
        assertThat(trailSnapshot().copy(elevationLowMeters = -1.4, elevationHighMeters = 2.3).hasPlaceholderHeights)
            .isFalse()
        assertThat(trailSnapshot().copy(elevationLowMeters = 0.0, elevationHighMeters = 0.6).hasPlaceholderHeights)
            .isFalse()
        // Below the sea to the shore, as by the Dead Sea or behind a dike.
        assertThat(trailSnapshot().copy(elevationLowMeters = -4.0, elevationHighMeters = 0.0).hasPlaceholderHeights)
            .isFalse()
        // A route with no heights at all is told apart already: it carries none.
        assertThat(trailSnapshot().copy(elevationLowMeters = null, elevationHighMeters = null).hasPlaceholderHeights)
            .isFalse()
        assertThat(trailSnapshot().hasPlaceholderHeights).isFalse()
    }

    @Test
    fun aRouteBuiltFromFixesWithNoAltitudeCarriesNoHeightsAndOneOfZerosCarriesPlaceholders() {
        fun hike(elevation: Double?) = Hike(
            id = HikeId("coast"),
            title = "Coast",
            distanceMeters = 330.0,
            dateEpochMillis = 0L,
            route = List(4) { index ->
                RouteCoordinate(latitude = 47.63 + index * 0.001, longitude = 12.86, elevationMeters = elevation)
            }
        )

        val noAltitude = SharedTrailSnapshot.fromHike(hike(elevation = null), updatedAtEpochMillis = 0L)
        assertThat(noAltitude.elevationHighMeters).isNull()
        assertThat(noAltitude.elevationProfileMeters).isNull()
        assertThat(noAltitude.hasPlaceholderHeights).isFalse()

        val zeros = SharedTrailSnapshot.fromHike(hike(elevation = 0.0), updatedAtEpochMillis = 0L)
        assertThat(zeros.elevationHighMeters).isEqualTo(0.0)
        assertThat(zeros.hasPlaceholderHeights).isTrue()
    }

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

    @Test
    fun hasSameTrailContentIgnoresTimestampsAndLiveWalkStateWhileDetectingAllTrailChanges() {
        val base = trailSnapshot(total = 10_000.0)
        val walk = SharedTrailSnapshot.Walk(
            state = SharedTrailSnapshot.Walk.State.ACTIVE,
            coveredFraction = 0.35,
            furthestDistanceMeters = 3_500.0,
            activeSeconds = 1_200.0,
            startedAtEpochMillis = 1_750_000_000_000L,
            metersLeft = 6_500.0
        )
        val sameTrailDifferentRuntime = trailSnapshot(total = 10_000.0, along = 3_500.0, walk = walk)
            .copy(updatedAtEpochMillis = 1_750_000_999_000L)

        assertThat(base.hasSameTrailContent(sameTrailDifferentRuntime)).isTrue()
        assertThat(base.hasSameTrailContent(base.copy(hikeId = HikeId("other")))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(title = "Renamed Loop"))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(tintHex = "#D85A17FF"))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(totalDistanceMeters = 9_500.0))).isFalse()
        assertThat(
            base.hasSameTrailContent(
                base.copy(polyline = listOf(GeoCoordinate(47.63, 12.86), GeoCoordinate(47.65, 12.88)))
            )
        ).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(pauseIndices = listOf(1)))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(elevationLowMeters = 580.0))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(elevationHighMeters = 950.0))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(elevationGainMeters = 450.0))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(elevationLossMeters = 390.0))).isFalse()
        assertThat(base.hasSameTrailContent(base.copy(elevationProfileMeters = listOf(600.0, 900.0)))).isFalse()
        assertThat(
            base.copy(elevationProfileMeters = listOf(600.0, 900.0, 600.0)).hasSameTrailContent(
                base.copy(
                    elevationProfileMeters = listOf(600.0, 900.0, 600.0),
                    elevationProfilePauseIndices = listOf(1)
                )
            )
        ).isFalse()
        assertThat(
            base.hasSameTrailContent(sameTrailDifferentRuntime.copy(walk = walk.copy(ascentLeftMeters = 120.0)))
        ).isTrue()
    }

    @Test
    fun aRecordingsClockIsTheElapsedTimeItCarriesAndRunsOnFromIt() {
        val written = 1_750_000_000_000L
        val recording = SharedRecordingSnapshot(
            sessionId = "session",
            startedAtEpochMillis = written - 2_100_000L,
            distanceMeters = 3_420.0,
            pointCount = 185,
            polyline = emptyList(),
            elapsedSeconds = 2_040.0,
            updatedAtEpochMillis = written
        )

        assertThat(recording.recordedSeconds).isEqualTo(2_040.0)
        assertThat(recording.clockStartEpochMillis).isEqualTo(written - 2_040_000L)
        assertThat(recording.clockSecondsAt(written + 600_000L)).isEqualTo(2_640.0)
        // A redraw dated before the write never takes the clock back.
        assertThat(recording.clockSecondsAt(written - 60_000L)).isEqualTo(2_040.0)
    }

    @Test
    fun aRecordingFromAWriterWithNoClockCountsFromItsStart() {
        val written = 1_750_000_000_000L
        val recording = SharedRecordingSnapshot(
            sessionId = "session",
            startedAtEpochMillis = written - 2_100_000L,
            distanceMeters = 0.0,
            pointCount = 0,
            polyline = emptyList(),
            elapsedSeconds = Double.NaN,
            updatedAtEpochMillis = written
        )

        assertThat(recording.recordedSeconds).isEqualTo(2_100.0)
        assertThat(recording.copy(elapsedSeconds = null).clockStartEpochMillis).isEqualTo(written - 2_100_000L)
        assertThat(recording.copy(startedAtEpochMillis = written + 5_000L, elapsedSeconds = null).recordedSeconds)
            .isEqualTo(0.0)
    }
}
