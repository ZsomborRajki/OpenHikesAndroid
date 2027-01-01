package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import org.junit.Test

class KeptTileCorridorTest {
    @Test
    fun keepsTheTileUnderTheLine() {
        val corridor = KeptTileCorridor.around(northwardLine())

        assertThat(corridor.contains(tileAt(START_LATITUDE + 0.01, START_LONGITUDE))).isTrue()
    }

    @Test
    fun keepsTilesWithinTheBufferAndNoFarther() {
        val corridor = KeptTileCorridor.around(northwardLine())
        val latitude = START_LATITUDE + 0.02

        assertThat(corridor.contains(tileAt(latitude, START_LONGITUDE + eastMeters(1_000.0, latitude)))).isTrue()
        assertThat(corridor.contains(tileAt(latitude, START_LONGITUDE - eastMeters(1_000.0, latitude)))).isTrue()
        assertThat(corridor.contains(tileAt(latitude, START_LONGITUDE + eastMeters(3_000.0, latitude)))).isFalse()
        assertThat(corridor.contains(tileAt(START_LATITUDE + 0.2, START_LONGITUDE))).isFalse()
    }

    @Test
    fun aPauseIsNotTrail() {
        val jumpLatitude = START_LATITUDE + 0.2
        val paused = listOf(
            point(START_LATITUDE, START_LONGITUDE),
            point(START_LATITUDE + 0.01, START_LONGITUDE),
            point(jumpLatitude, START_LONGITUDE, RouteBoundary.PAUSED),
            point(jumpLatitude + 0.01, START_LONGITUDE)
        )
        val unbroken = paused.map { it.copy(boundary = null) }
        val middleOfTheGap = tileAt((START_LATITUDE + jumpLatitude) / 2.0, START_LONGITUDE)

        assertThat(KeptTileCorridor.around(paused).contains(middleOfTheGap)).isFalse()
        assertThat(KeptTileCorridor.around(unbroken).contains(middleOfTheGap)).isTrue()
        assertThat(KeptTileCorridor.around(paused).contains(tileAt(jumpLatitude + 0.005, START_LONGITUDE))).isTrue()
    }

    @Test
    fun aLonePointKeepsTheCircleAroundIt() {
        val corridor = KeptTileCorridor.around(listOf(point(START_LATITUDE, START_LONGITUDE)))

        assertThat(corridor.contains(tileAt(START_LATITUDE, START_LONGITUDE))).isTrue()
        assertThat(corridor.contains(tileAt(START_LATITUDE + 0.009, START_LONGITUDE))).isTrue()
        assertThat(corridor.contains(tileAt(START_LATITUDE + 0.05, START_LONGITUDE))).isFalse()
    }

    @Test
    fun aLongLineIsCoveredAcrossItsChunkSeams() {
        val longLine = (0..199).map { point(START_LATITUDE + it * 0.001, START_LONGITUDE + it * 0.001) }
        val corridor = KeptTileCorridor.around(longLine)

        longLine.forEach { coordinate ->
            assertThat(corridor.contains(tileAt(coordinate.latitude, coordinate.longitude))).isTrue()
        }
    }

    @Test
    fun aLineAcrossThe180thMeridianKeepsTheTilesOnBothItsSidesAndNoneAroundTheWorld() {
        val eastward = listOf(179.97, 179.995, -179.995, -179.97).map { point(FIJI_LATITUDE, it) }

        listOf(eastward, eastward.reversed()).forEach { line ->
            val corridor = KeptTileCorridor.around(line)

            listOf(179.98, 179.999, -179.999, -179.98).forEach { longitude ->
                assertThat(corridor.contains(tileAt(FIJI_LATITUDE, longitude))).isTrue()
            }
            listOf(-170.0, 0.0, 170.0).forEach { longitude ->
                assertThat(corridor.contains(tileAt(FIJI_LATITUDE, longitude))).isFalse()
            }
        }
    }

    @Test
    fun aLineThatEndsShortOfThe180thMeridianKeepsTheTilesNearItOnTheOtherSide() {
        val corridor = KeptTileCorridor.around(listOf(point(FIJI_LATITUDE, 179.98), point(FIJI_LATITUDE, 179.999)))

        assertThat(corridor.contains(tileAt(FIJI_LATITUDE, -179.997))).isTrue()
        assertThat(corridor.contains(tileAt(FIJI_LATITUDE, -179.9))).isFalse()
    }

    @Test
    fun anEmptyRouteKeepsNothing() {
        val corridor = KeptTileCorridor.around(emptyList())

        assertThat(corridor.isEmpty).isTrue()
        assertThat(corridor.contains(tileAt(START_LATITUDE, START_LONGITUDE))).isFalse()
    }

    @Test
    fun aWorldTileHoldsEveryLine() {
        val corridor = KeptTileCorridor.around(northwardLine())

        assertThat(corridor.contains(z = 0, x = 0, y = 0)).isTrue()
    }

    private fun northwardLine(): List<RouteCoordinate> =
        (0..10).map { point(START_LATITUDE + it * 0.005, START_LONGITUDE) }

    private fun point(latitude: Double, longitude: Double, boundary: RouteBoundary? = null) =
        RouteCoordinate(latitude = latitude, longitude = longitude, boundary = boundary)

    private fun eastMeters(meters: Double, latitude: Double): Double =
        meters / (METERS_PER_DEGREE * cos(latitude * PI / 180.0))

    private fun tileAt(latitude: Double, longitude: Double, z: Int = ZOOM): KeptTileKey {
        val n = (1 shl z).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = latitude * PI / 180.0
        val y = floor((1.0 - ln(tan(radians) + 1.0 / cos(radians)) / PI) / 2.0 * n).toInt()
        return KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z, x, y)
    }

    private companion object {
        const val START_LATITUDE = 47.0
        const val START_LONGITUDE = 11.0
        const val FIJI_LATITUDE = -16.8
        const val ZOOM = 16
        const val METERS_PER_DEGREE = 111_320.0
    }
}
