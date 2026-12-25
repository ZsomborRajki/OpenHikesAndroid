package app.openhikes.core.testing

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.MvtLayer
import app.openhikes.core.common.vectortile.MvtPoint
import app.openhikes.core.common.vectortile.MvtPolygon
import app.openhikes.core.common.vectortile.MvtValue
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.pmtiles.PMTilesWriter

/**
 * Deterministic z14 vector tile fixture (around Thumsee) containing forest and meadow ground,
 * a stream crossing a footpath, a river entering a lake, a culvert under a minor road, and both
 * a seasonal stream reach and a seasonal water area.
 */
object WaterwayTileFixture {
    const val EXTENT = MapboxVectorTile.DEFAULT_EXTENT
    val TILE_ADDRESS = TileAddress(z = 14, x = 8776, y = 5714)

    val STREAM_POINTS: List<MvtPoint> = listOf(
        MvtPoint(300, 500),
        MvtPoint(900, 1100),
        MvtPoint(1400, 1600),
        MvtPoint(1800, 2100),
        MvtPoint(1600, 2700),
        MvtPoint(1400, 3100)
    )
    val SEASONAL_STREAM_POINTS: List<MvtPoint> = listOf(MvtPoint(300, 500), MvtPoint(900, 1100))
    val CULVERT_STREAM_POINTS: List<MvtPoint> = listOf(MvtPoint(1680, 1950), MvtPoint(1800, 2100))
    val RIVER_POINTS: List<MvtPoint> = listOf(MvtPoint(250, 3550), MvtPoint(1400, 3100), MvtPoint(2450, 2750))
    val PATH_POINTS: List<MvtPoint> = listOf(MvtPoint(700, 1900), MvtPoint(1400, 1600), MvtPoint(2200, 1300))
    val ROAD_POINTS: List<MvtPoint> = listOf(MvtPoint(1200, 2300), MvtPoint(2300, 1800))

    val LAKE_POLYGON: MvtPolygon = rectPolygon(minX = 2300, minY = 2100, maxX = 3700, maxY = 3300)
    val SEASONAL_WATER_POLYGON: MvtPolygon = rectPolygon(minX = 2500, minY = 850, maxX = 3500, maxY = 1500)
    val FOREST_POLYGON: MvtPolygon = rectPolygon(minX = 0, minY = 0, maxX = 2800, maxY = 2600)
    val MEADOW_POLYGON: MvtPolygon = rectPolygon(minX = 0, minY = 2600, maxX = EXTENT, maxY = EXTENT)
    val EARTH_POLYGON: MvtPolygon = rectPolygon(minX = 0, minY = 0, maxX = EXTENT, maxY = EXTENT)
    val SPRING_POINT: MvtPoint = MvtPoint(1450, 1520)
    private const val MOVE_TO_ONE_CMD = 1 or (1 shl 3)

    fun basemapTile(): MapboxVectorTile = MapboxVectorTile(
        layers = mapOf(
            "earth" to MvtLayer(
                name = "earth",
                extent = EXTENT,
                features = listOf(polygonFeature("earth", EARTH_POLYGON))
            ),
            "landcover" to MvtLayer(
                name = "landcover",
                extent = EXTENT,
                features = listOf(
                    polygonFeature("forest", FOREST_POLYGON),
                    polygonFeature("meadow", MEADOW_POLYGON)
                )
            ),
            "water" to MvtLayer(
                name = "water",
                extent = EXTENT,
                features = listOf(
                    polygonFeature("lake", LAKE_POLYGON),
                    polygonFeature("lake", SEASONAL_WATER_POLYGON),
                    lineFeature("river", RIVER_POINTS),
                    lineFeature("stream", STREAM_POINTS)
                )
            ),
            "roads" to MvtLayer(
                name = "roads",
                extent = EXTENT,
                features = listOf(lineFeature("minor_road", ROAD_POINTS))
            ),
            "pois" to MvtLayer(
                name = "pois",
                extent = EXTENT,
                features = listOf(
                    MvtFeature(
                        type = MvtGeometryType.POINT,
                        properties = mapOf("kind" to MvtValue.Text("spring")),
                        geometry = encodePoint(SPRING_POINT)
                    )
                )
            )
        )
    )

    fun extrasTile(): MapboxVectorTile = MapboxVectorTile(
        layers = mapOf(
            "paths" to MvtLayer(
                name = "paths",
                extent = EXTENT,
                features = listOf(
                    MvtFeature(
                        type = MvtGeometryType.LINE_STRING,
                        properties = mapOf(
                            "kind" to MvtValue.Text("footway"),
                            "is_bridge" to MvtValue.Bool(true)
                        ),
                        geometry = MvtGeometryCodec.encodeLines(listOf(PATH_POINTS))
                    )
                )
            ),
            "intermittent" to MvtLayer(
                name = "intermittent",
                extent = EXTENT,
                features = listOf(
                    lineFeature("stream", SEASONAL_STREAM_POINTS),
                    polygonFeature("water", SEASONAL_WATER_POLYGON)
                )
            ),
            "culverts" to MvtLayer(
                name = "culverts",
                extent = EXTENT,
                features = listOf(lineFeature("stream", CULVERT_STREAM_POINTS))
            )
        )
    )

    fun basemapTileBytes(): ByteArray = MapboxVectorTile.encode(basemapTile())

    fun extrasTileBytes(): ByteArray = MapboxVectorTile.encode(extrasTile())

    fun basemapPmtilesArchiveBytes(tile: TileAddress = TILE_ADDRESS): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = tile.z, x = tile.x, y = tile.y, payload = basemapTileBytes()))
    )

    fun extrasPmtilesArchiveBytes(tile: TileAddress = TILE_ADDRESS): ByteArray = PMTilesWriter.buildArchive(
        tiles = listOf(PMTilesWriter.TileSpec(z = tile.z, x = tile.x, y = tile.y, payload = extrasTileBytes()))
    )

    private fun lineFeature(kind: String, points: List<MvtPoint>): MvtFeature = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf("kind" to MvtValue.Text(kind)),
        geometry = MvtGeometryCodec.encodeLines(listOf(points))
    )

    private fun polygonFeature(kind: String, polygon: MvtPolygon): MvtFeature = MvtFeature(
        type = MvtGeometryType.POLYGON,
        properties = mapOf("kind" to MvtValue.Text(kind)),
        geometry = MvtGeometryCodec.encodePolygons(listOf(polygon))
    )

    private fun rectPolygon(minX: Int, minY: Int, maxX: Int, maxY: Int): MvtPolygon = MvtPolygon(
        outer = listOf(
            MvtPoint(minX, minY),
            MvtPoint(maxX, minY),
            MvtPoint(maxX, maxY),
            MvtPoint(minX, maxY)
        )
    )

    private fun encodePoint(point: MvtPoint): IntArray = intArrayOf(
        MOVE_TO_ONE_CMD,
        (point.x shl 1) xor (point.x shr Int.SIZE_BITS - 1),
        (point.y shl 1) xor (point.y shr Int.SIZE_BITS - 1)
    )
}
