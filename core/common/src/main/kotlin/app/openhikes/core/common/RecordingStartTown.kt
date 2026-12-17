package app.openhikes.core.common

import app.openhikes.core.common.vectortile.MapboxVectorTile
import app.openhikes.core.common.vectortile.MvtFeature
import app.openhikes.core.common.vectortile.MvtGeometryCodec
import app.openhikes.core.common.vectortile.MvtGeometryType
import app.openhikes.core.common.vectortile.OpenHikesLabelCategory
import app.openhikes.core.common.vectortile.OpenHikesLabelTileComposer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapNameLanguage
import app.openhikes.core.model.RouteGeometry
import app.openhikes.core.model.TileAddress
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.sinh
import kotlin.math.tan

/**
 * The town a recording started in, read from the map's own basemap tiles rather than asked of a
 * geocoding service: the start of a walk is where the hiker parks, and it stays on the device when
 * the area is downloaded.
 *
 * ## What counts as the town
 *
 * The nearest city, town or village label in the basemap's `places` layer within [REACH_METERS].
 * A label stands at a settlement's middle and says nothing of its edges, so a start between two
 * villages is named for the nearer one, and a start at a border can be named for the town across
 * it: the name says where the walk began, not which municipality owns the car park. Hamlets, farms,
 * named spots nobody lives at and a city's quarters are left out, so a walk from the edge of a city
 * is named for the city. Which label is which, and which of its names is written, is decided as
 * the map decides it ([OpenHikesLabelCategory.place], [OpenHikesLabelTileComposer.name]), so the
 * walk is named the way the map labels its town. A start with no settlement within reach, deep in
 * the hills or at sea, has no town, and the walk keeps the name it would have had without one.
 *
 * ## Which tiles
 *
 * Zoom [TILE_ZOOM] tiles carry every village (measured on the planet build of December 2026: a
 * zoom 10 tile leaves out villages a zoom 11 tile has). The start's own tile and the three toward
 * its nearest corner are read, so at least half a tile, about 6 km in the Alps, lies on every side.
 */
object RecordingStartTown {
    const val TILE_ZOOM = 11
    const val REACH_METERS = 10_000.0

    /**
     * The largest tile read, unpacked. A zoom 11 basemap tile is a few hundred kilobytes even over
     * a capital; one past this is not a tile the map would draw either, and is skipped unread.
     */
    const val MAX_TILE_BYTES = 4 * 1024 * 1024

    private const val PLACES_LAYER = "places"
    private const val KIND = "kind"
    private const val KIND_DETAIL = "kind_detail"
    private const val NAME = "name"
    private const val HALF = 0.5
    private const val MAX_MERCATOR_LATITUDE = 85.05112878
    private const val DEGREES_CIRCLE = 360.0
    private const val HALF_CIRCLE_DEGREES = 180.0
    private val SETTLEMENTS = setOf(
        OpenHikesLabelCategory.CITY,
        OpenHikesLabelCategory.TOWN,
        OpenHikesLabelCategory.VILLAGE
    )

    /** The tile [coordinate] is in at [TILE_ZOOM], then the three toward its nearest corner. */
    fun tilesAround(coordinate: GeoCoordinate): List<TileAddress> {
        val count = 1 shl TILE_ZOOM
        val latitude = coordinate.latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE)
        val fx = (coordinate.longitude + HALF_CIRCLE_DEGREES) / DEGREES_CIRCLE * count
        val fy = (1.0 - asinh(tan(Math.toRadians(latitude))) / PI) / 2.0 * count
        val x = floor(fx).toInt().coerceIn(0, count - 1)
        val y = floor(fy).toInt().coerceIn(0, count - 1)
        val stepX = if (fx - x < HALF) -1 else 1
        val stepY = if (fy - y < HALF) -1 else 1
        // Columns wrap at the antimeridian; rows end at the poles.
        val nextX = Math.floorMod(x + stepX, count)
        val nextY = y + stepY
        return buildList {
            add(TileAddress(TILE_ZOOM, x, y))
            add(TileAddress(TILE_ZOOM, nextX, y))
            if (nextY in 0 until count) {
                add(TileAddress(TILE_ZOOM, x, nextY))
                add(TileAddress(TILE_ZOOM, nextX, nextY))
            }
        }
    }

    /**
     * The name of the settlement nearest [coordinate] in [tiles] (raw, unpacked MVT bytes keyed by
     * their address), in [language] ([MapNameLanguage]) where the map has that name, or `null` when
     * none is within
     * [REACH_METERS]. A tile that cannot be read, or is over [MAX_TILE_BYTES], counts as one with
     * nothing in it.
     */
    fun townName(tiles: Map<TileAddress, ByteArray>, coordinate: GeoCoordinate, language: String): String? {
        val keys = setOf(KIND, KIND_DETAIL, NAME, MapNameLanguage.nameKey(language))
        var bestName: String? = null
        var bestMeters = Double.POSITIVE_INFINITY
        for ((address, bytes) in tiles) {
            val tile = bytes.takeIf { it.size <= MAX_TILE_BYTES }?.let { readable ->
                runCatching {
                    MapboxVectorTile.decode(readable, layerNames = setOf(PLACES_LAYER), propertyKeys = keys)
                }.getOrNull()
            }
            val layer = tile?.layers?.get(PLACES_LAYER) ?: continue
            for (feature in layer.features) {
                val (name, point) = settlementName(feature, language)
                    ?.let { name -> firstPoint(feature.geometry)?.let { point -> name to point } }
                    ?: continue
                val meters = RouteGeometry.distanceMeters(
                    coordinate,
                    coordinateOf(address, layer.extent, point.first, point.second)
                )
                val isNearer = meters < bestMeters || (meters == bestMeters && name < bestName.orEmpty())
                if (meters <= REACH_METERS && isNearer) {
                    bestName = name
                    bestMeters = meters
                }
            }
        }
        return bestName
    }

    private fun settlementName(feature: MvtFeature, language: String): String? {
        val isSettlement = feature.type == MvtGeometryType.POINT &&
            OpenHikesLabelCategory.place(feature.string(KIND), feature.string(KIND_DETAIL)) in SETTLEMENTS
        return if (isSettlement) HikeTitle.bounded(OpenHikesLabelTileComposer.name(feature, language)) else null
    }

    private fun firstPoint(geometry: IntArray): Pair<Int, Int>? {
        var first: Pair<Int, Int>? = null
        MvtGeometryCodec.walk(geometry) { _, x, y -> if (first == null) first = x to y }
        return first
    }

    private fun coordinateOf(address: TileAddress, extent: Int, x: Int, y: Int): GeoCoordinate {
        val count = (1L shl address.z).toDouble()
        val longitude = (address.x + x.toDouble() / extent) / count * DEGREES_CIRCLE - HALF_CIRCLE_DEGREES
        val fractionY = (address.y + y.toDouble() / extent) / count
        val latitude = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * fractionY))))
        // A tile's buffer can reach past the antimeridian.
        val wrapped = (longitude + HALF_CIRCLE_DEGREES).mod(DEGREES_CIRCLE) - HALF_CIRCLE_DEGREES
        return GeoCoordinate(latitude.coerceIn(-MAX_MERCATOR_LATITUDE, MAX_MERCATOR_LATITUDE), wrapped)
    }
}
