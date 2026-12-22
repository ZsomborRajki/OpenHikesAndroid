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
import app.openhikes.core.testing.CountryRouteSquareFixture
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
import org.maplibre.spatialk.geojson.MultiLineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.geojson.toJson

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

        val lines = features.features.filter { it.geometry is MultiLineString }
        assertThat(lines.map { it.properties[HikingRoutesRenderPlan.NETWORKS_PROPERTY]?.jsonPrimitive?.int })
            .contains((RouteNetworkSet.INTERNATIONAL + RouteNetworkSet.LOCAL).bits)
        assertThat(lines.all { HikingRoutesRenderPlan.SIGN_PROPERTY !in it.properties }).isTrue()

        val texts = tilesWithSigns(square, tile.z).flatMap { signed ->
            HikingRoutesTileFeatures.build(signed, listOf(square), measure).features
                .filter { it.geometry is Point }
                .map { signOf(it)?.text }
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
            .map { signOf(it)?.network }
        assertThat(signs).isNotEmpty()
        assertThat(signs.toSet()).containsExactly(RouteNetwork.INTERNATIONAL)
    }

    @Test
    fun aLineIsCutToTheStretchesThatReachTheTileEndsKept() {
        val longLine = (0..200).map { RouteSquareFile.Point(47_700_000, 12_700_000 + it * 2_000) }
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", longLine))
        val tile = tileAt(latitude = 47.70, longitude = 12.84, zoom = 13)

        val pieces = build(tile, square).lines()

        assertThat(pieces).hasSize(1)
        val longitudes = pieces.single().map { it.longitude }
        assertThat(longitudes.first()).isGreaterThan(12.7)
        assertThat(longitudes.last()).isLessThan(13.1)
        assertThat(longitudes.size).isLessThan(longLine.size)
    }

    @Test
    fun verticesWithinHalfAPixelOfTheLastKeptAreLeftOutAndTheEndIsAlwaysKept() {
        val dense = (0..400).map { RouteSquareFile.Point(47_700_000, 12_830_000 + it * 11) }
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", dense))
        val tile = tileAt(latitude = 47.70, longitude = 12.8302, zoom = 6)

        val piece = build(tile, square).lines().single()

        assertThat(piece).hasSize(2)
        assertThat(piece.last().longitude).isWithin(1e-9).of(12.8344)
    }

    /** MapLibre leaves a line no longer than the source's tolerance out of the tile it builds. */
    @Test
    fun aLineTooShortForMapLibreToDrawIsNotWrittenAndOneJustLongerIs() {
        val tile = tileAt(latitude = 47.70, longitude = 12.83, zoom = 6)
        fun linesOfLength(pixels: Double): List<List<Position>> {
            val degrees = pixels * 360 / (512 * 64)
            val points = listOf(0.0, degrees).map { RouteSquareFile.Point(47_700_000, 12_830_000 + (it * 1e6).toInt()) }
            return build(tile, DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", points))).lines()
        }

        assertThat(linesOfLength(pixels = 0.37)).isEmpty()
        assertThat(linesOfLength(pixels = 0.38)).hasSize(1)
    }

    /** MapLibre measures a line as it is handed over, before it cuts it to the tile, so a long one is kept whole. */
    @Test
    fun aLongLineOfWhichTheTileHoldsLessThanTheToleranceIsWritten() {
        val tile = tileAt(latitude = 47.70, longitude = 12.83, zoom = 6)
        val across = 360.0 / 64
        val reachesFrom = (tile.x + 1) * across - 180 + across * HikingRoutesTileFeatures.REACH_DP / 512
        val points = listOf(-across * 0.1 / 512, across / 4)
            .map { RouteSquareFile.Point(47_700_000, ((reachesFrom + it) * 1e6).toInt()) }

        val lines = build(tile, DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", points))).lines()

        assertThat(lines.single()).hasSize(2)
    }

    /**
     * Zoomed out over a country, one tile holds four overview squares of 22,000 lines. With a feature a
     * line its GeoJSON was 7 million characters, and a map asks for several such tiles at once.
     */
    @Test
    fun aTileOverACrowdedCountryIsOneFeatureForAllTheLinesDrawnAlike() {
        val tile = tileAt(latitude = 49.0, longitude = 11.0, zoom = 6)
        val squares = HikingRoutesTileFeatures.neededSquares(tile).map { square ->
            val bounds = square.bounds
            val file = CountryRouteSquareFixture.square(bounds.southLat.toInt(), bounds.westLon.toInt())
            DrawnRouteSquare.from(file, square)
        }

        val features = HikingRoutesTileFeatures.build(tile, squares, measure)
        val lines = features.features.filter { it.geometry is MultiLineString }

        assertThat(squares.sumOf { it.lines.size }).isAtLeast(4 * CountryRouteSquareFixture.LINE_COUNT)
        assertThat(lines.map { it.properties[HikingRoutesRenderPlan.NETWORKS_PROPERTY]?.jsonPrimitive?.int })
            .containsExactly(
                RouteNetworkSet.NATIONAL.bits,
                (RouteNetworkSet.NATIONAL + RouteNetworkSet.INTERNATIONAL).bits
            )
        // Every line that stands in the tile is there, each by its first point, but for the four in ten
        // that are a third of a dp long.
        val written = lines.flatMap { (it.geometry as MultiLineString).coordinates }.map { it.first() }.toSet()
        val inTile = squares.flatMap { it.lines }
            .filter { it.isIn(tile) && it.east - it.west > 0.01 }
            .map { Position(longitude = it.longitudes.first(), latitude = it.latitudes.first()) }
        assertThat(inTile.size).isAtLeast(CountryRouteSquareFixture.LINE_COUNT / 2)
        assertThat(inTile.count { it !in written }).isEqualTo(0)
        assertThat(features.toJson().length).isLessThan(MOST_TILE_CHARACTERS)
    }

    @Test
    fun aLineAcrossTheAntimeridianIsMovedAWorldsWidthToMeetATileAtTheOtherEdge() {
        val crossing =
            listOf(RouteSquareFile.Point(-16_800_000, 179_900_000), RouteSquareFile.Point(-16_800_000, -179_900_000))
        val square = DrawnRouteSquare.from(file(RouteNetwork.NATIONAL, "nwn", crossing))
        val westEdge = tileAt(latitude = -16.8, longitude = -179.95, zoom = 9)
        val eastEdge = tileAt(latitude = -16.8, longitude = 179.95, zoom = 9)

        val west = build(westEdge, square).lines().single()
        val east = build(eastEdge, square).lines().single()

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
        assertThat(build(far, DrawnRouteSquare.from(thumsee))).isEmpty()
    }

    /** Every tile of [zoom] one of [square]'s signs stands in. */
    private fun tilesWithSigns(square: DrawnRouteSquare, zoom: Int): Set<TileAddress> {
        val placed = square.waymarks(HikingRoutesRenderPlan.slippyZoom(zoom), measure)
        return (0 until placed.size)
            .map { tileAt(Mercator.latitude(placed.y(it)), Mercator.longitude(placed.x(it)), zoom) }
            .toSet()
    }

    private fun build(tile: TileAddress, square: DrawnRouteSquare): List<Feature<Geometry, JsonObject>> =
        HikingRoutesTileFeatures.build(tile, listOf(square), measure).features

    private fun signOf(feature: Feature<Geometry, JsonObject>) = HikingRouteSignImage.sign(
        feature.properties.getValue(HikingRoutesRenderPlan.SIGN_PROPERTY).jsonPrimitive.content
    )

    private fun List<Feature<Geometry, JsonObject>>.lines(): List<List<Position>> =
        flatMap { (it.geometry as? MultiLineString)?.coordinates.orEmpty() }

    private fun DrawnRouteSquare.Line.isIn(tile: TileAddress): Boolean =
        tileAt(south, west, tile.z) == tile && tileAt(north, east, tile.z) == tile

    private fun tileAt(latitude: Double, longitude: Double, zoom: Int): TileAddress {
        val n = (1 shl zoom).toDouble()
        val x = floor((longitude + 180.0) / 360.0 * n).toInt()
        val radians = Math.toRadians(latitude)
        val y = floor((1.0 - ln(tan(radians) + 1.0 / kotlin.math.cos(radians)) / Math.PI) / 2.0 * n).toInt()
        return TileAddress(z = zoom, x = x, y = y)
    }

    private companion object {
        const val MOST_TILE_CHARACTERS = 3_000_000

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
