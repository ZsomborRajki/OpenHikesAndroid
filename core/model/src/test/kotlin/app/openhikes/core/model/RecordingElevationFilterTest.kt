package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecordingElevationFilterTest {
    @Test
    fun fallsBackToTrustedGpsElevationWhenNoBarometerSamplesArrive() {
        val filter = RecordingElevationFilter()
        val trustedFix = fixWithElevation(elevation = 612.0, verticalAccuracy = 4.0)
        val untrustedFix = fixWithElevation(elevation = 999.0, verticalAccuracy = 50.0)

        assertThat(filter.isBarometric).isFalse()
        assertThat(filter.elevation(trustedFix)).isEqualTo(612.0)
        assertThat(filter.elevation(untrustedFix)).isNull()
    }

    @Test
    fun fusesBarometerDeltasWithSlowGpsAnchoring() {
        val filter = RecordingElevationFilter()
        // Cold start: barometer is active, but loose GPS does not seed anchor so fused elevation is null.
        filter.update(relativeAltitudeMeters = 0.0)
        assertThat(filter.isBarometric).isTrue()
        assertThat(filter.elevation(fixWithElevation(elevation = 500.0, verticalAccuracy = 40.0))).isNull()

        // First trusted GPS establishes anchor at 540m.
        assertThat(filter.elevation(fixWithElevation(elevation = 540.0, verticalAccuracy = 4.0)))
            .isWithin(1e-6).of(540.0)
        assertThat(filter.isBarometric).isTrue()

        // Barometer climbs +10m while noisy GPS claims +20m (560m); slow pull adds 2% of +10m residual = +0.2m.
        filter.update(relativeAltitudeMeters = 10.0)
        val fused = filter.elevation(fixWithElevation(elevation = 560.0, verticalAccuracy = 4.0))
        assertThat(fused).isWithin(1e-6).of(550.2)

        // Restart carries last elevation across pause/resume; first barometer sample re-baselines it.
        filter.restart(elevationMeters = fused)
        filter.update(relativeAltitudeMeters = 5.0)
        val baselineAfterResume = filter.elevation(fixWithElevation(elevation = 555.2, verticalAccuracy = 40.0))
        assertThat(baselineAfterResume).isWithin(1e-6).of(550.2)
        filter.update(relativeAltitudeMeters = 10.0)
        val climbedAfterResume = filter.elevation(fixWithElevation(elevation = 555.2, verticalAccuracy = 40.0))
        assertThat(climbedAfterResume).isWithin(1e-6).of(555.2)
    }

    @Test
    fun recordingTrailNamesEnforcesHalfDistanceFloorAndAlphabeticalTieBreak() {
        val names = RecordingTrailNames()
        names.add(meters = 400.0, trailName = "Zeta Trail")
        names.add(meters = 400.0, trailName = "Alpha Trail")
        // Total 1000m -> each is 40% (< 50%), so no dominant name.
        assertThat(names.dominantName(totalMeters = 1_000.0)).isNull()

        // Exact 50/50 tie across 800m -> alphabetical tie-break chooses Alpha Trail.
        assertThat(names.dominantName(totalMeters = 800.0)).isEqualTo("Alpha Trail")

        // Dominant named trail clears 50%.
        names.add(meters = 200.0, trailName = "Zeta Trail")
        assertThat(names.dominantName(totalMeters = 1_000.0)).isEqualTo("Zeta Trail")
    }

    private fun fixWithElevation(elevation: Double, verticalAccuracy: Double): LocationFix = LocationFix(
        latitude = 47.7184,
        longitude = 12.8317,
        timestampEpochMillis = 1_780_000_000_000L,
        horizontalAccuracyMeters = 5.0,
        elevationMeters = elevation,
        verticalAccuracyMeters = verticalAccuracy
    )
}
