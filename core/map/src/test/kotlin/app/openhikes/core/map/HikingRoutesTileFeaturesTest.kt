package app.openhikes.core.map

import app.openhikes.core.common.hikingroutes.DrawnRouteSquare
import app.openhikes.core.common.hikingroutes.RouteSquareFile
import app.openhikes.core.common.hikingroutes.WaymarkSign
import app.openhikes.core.common.hikingroutes.WaymarkSignMeasure
import app.openhikes.core.model.Mercator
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point

/**
 * One tile of the hiking-routes source: the squares it waits for, the lines that reach it, cut to
 * what the tile shows and carrying what the layers stroke them by, and the signs that stand in it.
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
    fun linesCarryTheirNetworksAndTheSignsTheirSquarePlacedStandAsPoints() {
        val tile = tileAt(latitude = 47.72, longitude = 12.84, zoom = 13)
        val square = DrawnRouteSquare.from(thumsee)
        val features = HikingRoutesTileFeatures.build(tile, listOf(square), measure)

        val lines = features.features.filter { it.geometry is LineString }
        assertThat(lines.map { it.properties[HikingRoutesRenderPlan.NETWORKS_PROPERTY]?.jsonPrimitive?.int })
            .contains((RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.LOCAL).bits)
        assertThat(lines.all { HikingRoutesRenderPlan.SIGN_PROPERTY !in it.properties }).isTrue()

        val texts = tilesWithSigns(square, tile.z).flatMap { signed ->
            HikingRoutesTileFeatures.build(signed, listOf(square), measure).features
                .filter { it.geometry is Point }
                .map { HikingRouteSignImage.sign(it.properties.getValue(HikingRoutesRenderPlan.SIGN_PROPERTY).jsonPrimitive.content)?.text }
        }
        assertThat(texts.toSet()).containsExactly("E4", "T1")
    }

    @Test
    fun aSignStandsOnlyInTheTileItIsInSoNoTileDrawsItTwice() {
        val square = DrawnRouteSquare.from(thumsee)
        val placed = square.waymarks(HikingRoutesRenderPlan.slippyZoom(13), measure)
        val drawn = tilesWithSigns(square, 13).sumOf { tile ->
            HikingRoutesTileFeatures.build(tile, listOf(square), measure).features.count { it.geometry is Point }
        }
        assertThat(drawn).isEqualTo(placed.size)
    }

    @Test
    fun onlyTheLongRoutesAreSignedFromFarOut() {
        val square = DrawnRouteSquare.from(thumsee)
        val signs = tilesWithSigns(square, 9)
            .flatMap { HikingRoutesTileFeatures.build(it, listOf(square), measure).features }
            .filter { it.geometry is Point }
            .map { HikingRouteSignImage.sign(it.properties.getValue(HikingRoutesRenderPlan.SIGN_PROPERTY).jsonPrimitive.content)?.network }
        assertThat(signs).isNotEmpty()
        assertThat(signs.toSet()).containsExactly(RouteNetwork.INTERNATIONAL)
    }

    @Test
    fun aLineIsCutToTheStretchesThatReachTheTileEndsKept() {
        val longLine = (0..200).map { RouteSquareFile.Point(47_700_000, 12_700_000 + it * 2_000) }
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", longLine))
        val tile = tileAt(latitude = 47.70, longitude = 12.84, zoom = 13)

        val pieces = HikingRoutesTileFeatures.build(tile, listOf(square), measure).features.lines().map { it.coordinates }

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

        val piece = HikingRoutesTileFeatures.build(tile, listOf(square), measure).features.lines().single().coordinates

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

        val west = HikingRoutesTileFeatures.build(westEdge, listOf(square), measure).features.lines().single().coordinates
        val east = HikingRoutesTileFeatures.build(eastEdge, listOf(square), measure).features.lines().single().coordinates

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
        assertThat(HikingRoutesTileFeatures.build(far, listOf(DrawnRouteSquare.from(thumsee)), measure).features).isEmpty()
    }

    /** Every tile of [zoom] one of [square]'s signs stands in. */
    private fun tilesWithSigns(square: DrawnRouteSquare, zoom: Int): Set<TileAddress> {
        val placed = square.waymarks(HikingRoutesRenderPlan.slippyZoom(zoom), measure)
        return (0 until placed.size)
            .map { tileAt(Mercator.latitude(placed.y(it)), Mercator.longitude(placed.x(it)), zoom) }
            .toSet()
    }

    private fun List<Feature<Geometry, JsonObject>>.lines(): List<LineString> = mapNotNull { it.geometry as? LineString }

    private fun tileAt(latitude: Double, longitude: Double, zoom: Int): TileAddress {
        val n = (1 shl zoom).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = Math.toRadians(latitude)
        val y = floor((1.0 - ln(tan(radians) + 1.0 / kotlin.math.cos(radians)) / Math.PI) / 2.0 * n).toInt()
        return TileAddress(z = zoom, x = x, y = y)
    }

    private companion object {
        /** Every sign as wide as it is high, as the layer draws one with no text. */
        val measure = WaymarkSignMeasure { WaymarkSign.SIDE }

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
