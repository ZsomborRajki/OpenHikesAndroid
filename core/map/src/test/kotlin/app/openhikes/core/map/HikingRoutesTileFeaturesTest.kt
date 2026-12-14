package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteSquareGrid
import app.openhikes.core.model.RouteSquareLevel
import app.openhikes.core.model.TileAddress
import com.google.common.truth.Correspondence
import com.google.common.truth.Truth.assertThat
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

/**
 * One tile of the hiking-routes source: the squares it waits for, and the lines that reach it,
 * cut to what the tile shows and carrying what the layers stroke and sign them by.
 */
class HikingRoutesTileFeaturesTest {
    @Test
    fun aTileWaitsForEverySquareOfItsZoomsLevelThatItsReachOverlaps() {
        val tile = tileAt(latitude = 47.72, longitude = 12.84, zoom = 13)
        val needed = HikingRoutesTileFeatures.neededSquares(tile)

        assertThat(HikingRoutesTileFeatures.level(tile)).isEqualTo(RouteSquareLevel.DETAIL)
        assertThat(needed).contains(RouteSquareGrid.square(RouteSquareLevel.DETAIL, 47.72, 12.84))
        assertThat(needed.map { it.level }.toSet()).containsExactly(RouteSquareLevel.DETAIL)
        assertThat(HikingRoutesTileFeatures.level(tileAt(47.72, 12.84, zoom = 6))).isEqualTo(RouteSquareLevel.OVERVIEW)
        assertThat(HikingRoutesTileFeatures.level(tileAt(47.72, 12.84, zoom = 9))).isEqualTo(RouteSquareLevel.REGION)
        assertThat(HikingRoutesTileFeatures.neededSquares(tileAt(47.72, 12.84, zoom = 5))).isEmpty()
    }

    @Test
    fun aTileAtTheMapsEastEdgeNeedsTheSquaresAcrossTheAntimeridian() {
        val east = TileAddress(z = 9, x = 511, y = 282)
        val columns = HikingRoutesTileFeatures.neededSquares(east).map { it.column }.toSet()
        assertThat(columns).containsAtLeast(RouteSquareLevel.REGION.columnCount - 1, 0)
    }

    @Test
    fun linesCarryTheirNetworksAndTheirSignsCutAtEachLayersThreshold() {
        val tile = tileAt(latitude = 47.72, longitude = 12.84, zoom = 13)
        val features = HikingRoutesTileFeatures.build(tile, listOf(DrawnRouteSquare.from(thumsee)))

        val shared = features.features.first {
            it.properties[HikingRoutesRenderPlan.NETWORKS_PROPERTY]?.jsonPrimitive?.int ==
                (RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.LOCAL).bits
        }
        val international = shared.properties[HikingRoutesRenderPlan.signsProperty(RouteNetwork.INTERNATIONAL)]
        val everyRoute = shared.properties[HikingRoutesRenderPlan.signsProperty(RouteNetwork.LOCAL)]
        assertThat(
            international?.jsonPrimitive?.content?.let(HikingRouteSignRow::fromImageId)?.signs?.map {
                it.reference
            }
        )
            .containsExactly("E4")
        assertThat(
            everyRoute?.jsonPrimitive?.content?.let(HikingRouteSignRow::fromImageId)?.signs?.map {
                it.reference
            }
        )
            .containsExactly("E4", "T1")
            .inOrder()

        val local = features.features.first {
            it.properties[HikingRoutesRenderPlan.NETWORKS_PROPERTY]?.jsonPrimitive?.int == RouteNetworkSet.LOCAL.bits
        }
        assertThat(local.properties.keys).doesNotContain(HikingRoutesRenderPlan.signsProperty(RouteNetwork.REGIONAL))
        assertThat(local.properties.keys).contains(HikingRoutesRenderPlan.signsProperty(RouteNetwork.LOCAL))
    }

    @Test
    fun aLineIsCutToTheStretchesThatReachTheTileEndsKept() {
        val longLine = (0..200).map { RouteSquareFile.Point(47_700_000, 12_700_000 + it * 2_000) }
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", longLine))
        val tile = tileAt(latitude = 47.70, longitude = 12.84, zoom = 13)

        val pieces = HikingRoutesTileFeatures.build(tile, listOf(square)).features.map { it.geometry.coordinates }

        assertThat(pieces).hasSize(1)
        val longitudes = pieces.single().map { it.longitude }
        assertThat(longitudes.first()).isGreaterThan(12.7)
        assertThat(longitudes.last()).isLessThan(13.1)
        assertThat(longitudes.size).isLessThan(longLine.size)
    }

    @Test
    fun verticesWithinHalfAPixelOfTheLastKeptAreLeftOutAndTheEndIsAlwaysKept() {
        val dense = (0..400).map { RouteSquareFile.Point(47_700_000, 12_830_000 + it) }
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", dense))
        val tile = tileAt(latitude = 47.70, longitude = 12.8302, zoom = 6)

        val piece = HikingRoutesTileFeatures.build(tile, listOf(square)).features.single().geometry.coordinates

        assertThat(piece).hasSize(2)
        assertThat(piece.last().longitude).isWithin(1e-9).of(12.8304)
    }

    @Test
    fun aLineAcrossTheAntimeridianIsMovedAWorldsWidthToMeetATileAtTheOtherEdge() {
        val crossing =
            listOf(RouteSquareFile.Point(-16_800_000, 179_900_000), RouteSquareFile.Point(-16_800_000, -179_900_000))
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", crossing))
        val westEdge = tileAt(latitude = -16.8, longitude = -179.95, zoom = 9)
        val eastEdge = tileAt(latitude = -16.8, longitude = 179.95, zoom = 9)

        val west = HikingRoutesTileFeatures.build(westEdge, listOf(square)).features.single().geometry.coordinates
        val east = HikingRoutesTileFeatures.build(eastEdge, listOf(square)).features.single().geometry.coordinates

        assertThat(
            west.map {
                it.longitude
            }
        ).comparingElementsUsing(Correspondence.tolerance(1e-9)).containsExactly(-180.1, -179.9).inOrder()
        assertThat(
            east.map {
                it.longitude
            }
        ).comparingElementsUsing(Correspondence.tolerance(1e-9)).containsExactly(179.9, 180.1).inOrder()
    }

    @Test
    fun linesThatDoNotReachTheTileAreNotWritten() {
        val far = tileAt(latitude = 46.0, longitude = 7.0, zoom = 13)
        assertThat(HikingRoutesTileFeatures.build(far, listOf(DrawnRouteSquare.from(thumsee))).features).isEmpty()
    }

    private fun tileAt(latitude: Double, longitude: Double, zoom: Int): TileAddress {
        val n = (1 shl zoom).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = Math.toRadians(latitude)
        val y = floor((1.0 - ln(tan(radians) + 1.0 / kotlin.math.cos(radians)) / Math.PI) / 2.0 * n).toInt()
        return TileAddress(z = zoom, x = x, y = y)
    }

    private companion object {
        val thumsee = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(
                RouteSquareFile.Route(9_001, mapOf("network" to "iwn", "ref" to "E4")),
                RouteSquareFile.Route(9_004, mapOf("network" to "lwn", "ref" to "T1"))
            ),
            lines = listOf(
                RouteSquareFile.Line(
                    RouteNetwork.INTERNATIONAL,
                    listOf(0, 1),
                    listOf(RouteSquareFile.Point(47_705_000, 12_800_000), RouteSquareFile.Point(47_718_000, 12_830_000))
                ),
                RouteSquareFile.Line(
                    RouteNetwork.LOCAL,
                    listOf(1),
                    listOf(RouteSquareFile.Point(47_718_000, 12_830_000), RouteSquareFile.Point(47_724_000, 12_825_000))
                )
            )
        )

        fun file(network: RouteNetwork, tag: String, points: List<RouteSquareFile.Point>) = RouteSquareFile(
            coordinateScale = 1_000_000,
            routes = listOf(RouteSquareFile.Route(1, mapOf("network" to tag, "ref" to "04"))),
            lines = listOf(RouteSquareFile.Line(network, listOf(0), points))
        )
    }
}
