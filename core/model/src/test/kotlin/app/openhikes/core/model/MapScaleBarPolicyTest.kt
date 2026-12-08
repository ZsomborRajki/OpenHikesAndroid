package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MapScaleBarPolicyTest {
    @Test
    fun oneDpCoversTheWholeWorldDividedByItsWidthAtTheEquator() {
        // The world is 512dp wide at zoom 0 and doubles with every level.
        assertThat(MapScaleBarPolicy.metersPerDp(latitude = 0.0, zoom = 0.0)).isWithin(0.01).of(78_271.52)
        assertThat(MapScaleBarPolicy.metersPerDp(latitude = 0.0, zoom = 1.0)).isWithin(0.01).of(39_135.76)
        assertThat(MapScaleBarPolicy.metersPerDp(latitude = 0.0, zoom = 15.0)).isWithin(0.001).of(2.3887)
    }

    @Test
    fun theSameZoomCoversLessGroundTowardThePoles() {
        val equator = MapScaleBarPolicy.metersPerDp(latitude = 0.0, zoom = 12.0)
        val alps = MapScaleBarPolicy.metersPerDp(latitude = 47.7215, zoom = 12.0)
        val arctic = MapScaleBarPolicy.metersPerDp(latitude = 60.0, zoom = 12.0)

        assertThat(alps).isLessThan(equator)
        assertThat(arctic).isWithin(0.001).of(equator / 2.0)
        assertThat(MapScaleBarPolicy.metersPerDp(latitude = -60.0, zoom = 12.0)).isWithin(1e-9).of(arctic)
        // Past the edge of the Mercator map the scale stays finite and positive.
        assertThat(MapScaleBarPolicy.metersPerDp(latitude = 90.0, zoom = 12.0)).isGreaterThan(0.0)
    }

    @Test
    fun readingCarriesTheZoomItWasTakenAt() {
        val reading = MapScaleBarPolicy.reading(latitude = 47.7215, zoom = 14.5)

        assertThat(reading.zoom).isEqualTo(14.5)
        assertThat(reading.metersPerDp).isEqualTo(MapScaleBarPolicy.metersPerDp(47.7215, 14.5))
    }

    @Test
    fun barStandsForTheWidestRoundDistanceThatFits() {
        // 96dp covers 240 m here, so 200 m is the widest round distance that fits.
        val bar = checkNotNull(resolve(metersPerDp = 2.5))

        assertThat(bar.value).isEqualTo(200)
        assertThat(bar.unit).isEqualTo(MapScaleUnit.METERS)
        assertThat(bar.widthDp).isWithin(1e-9).of(80.0)
    }

    @Test
    fun barIsNeverWiderThanTheRoomItIsGivenAtAnyZoom() {
        var zoom = 1.0
        while (zoom <= 20.0) {
            val metersPerDp = MapScaleBarPolicy.metersPerDp(latitude = 47.7215, zoom = zoom)
            DistanceUnit.entries.forEach { unit ->
                val bar = checkNotNull(MapScaleBarPolicy.resolve(metersPerDp, MAX_WIDTH_DP, unit))
                assertThat(bar.widthDp).isAtMost(MAX_WIDTH_DP)
                // Round distances are at most 2.64× apart (2,000 ft to 1 mi), so the bar stays legible.
                assertThat(bar.widthDp).isGreaterThan(MAX_WIDTH_DP / 2.65)
            }
            zoom += 0.25
        }
    }

    @Test
    fun metricBarSwitchesFromMetersToKilometersAtOneKilometer() {
        assertThat(resolve(metersPerDp = 10.0)).isEqualTo(MapScaleBar(500, MapScaleUnit.METERS, 50.0))
        assertThat(resolve(metersPerDp = 11.0)?.value).isEqualTo(1)
        assertThat(resolve(metersPerDp = 11.0)?.unit).isEqualTo(MapScaleUnit.KILOMETERS)
        assertThat(resolve(metersPerDp = 60.0)).isEqualTo(MapScaleBar(5, MapScaleUnit.KILOMETERS, 5_000.0 / 60.0))
    }

    @Test
    fun imperialBarSwitchesFromFeetToMilesAtOneMile() {
        // 96dp covers 1,000 m: 2,000 ft (610 m) fits, a mile (1,609 m) does not.
        val feet = checkNotNull(resolve(metersPerDp = 1_000.0 / MAX_WIDTH_DP, unit = DistanceUnit.IMPERIAL))
        assertThat(feet.value).isEqualTo(2_000)
        assertThat(feet.unit).isEqualTo(MapScaleUnit.FEET)

        val miles = checkNotNull(resolve(metersPerDp = 1_700.0 / MAX_WIDTH_DP, unit = DistanceUnit.IMPERIAL))
        assertThat(miles.value).isEqualTo(1)
        assertThat(miles.unit).isEqualTo(MapScaleUnit.MILES)
        assertThat(miles.widthDp).isWithin(1e-6).of(1_609.344 / (1_700.0 / MAX_WIDTH_DP))
    }

    @Test
    fun unknownScaleOrNoRoomDrawsNoBar() {
        assertThat(resolve(metersPerDp = 0.0)).isNull()
        assertThat(resolve(metersPerDp = -1.0)).isNull()
        assertThat(resolve(metersPerDp = Double.NaN)).isNull()
        assertThat(resolve(metersPerDp = Double.POSITIVE_INFINITY)).isNull()
        assertThat(MapScaleBarPolicy.resolve(metersPerDp = 2.5, maxWidthDp = 0.0, unit = DistanceUnit.METRIC)).isNull()
        // Less than a meter of map in the whole width.
        assertThat(resolve(metersPerDp = 0.001)).isNull()
    }

    private fun resolve(metersPerDp: Double, unit: DistanceUnit = DistanceUnit.METRIC): MapScaleBar? =
        MapScaleBarPolicy.resolve(metersPerDp = metersPerDp, maxWidthDp = MAX_WIDTH_DP, unit = unit)

    private companion object {
        const val MAX_WIDTH_DP = 96.0
    }
}
