package app.openhikes.core.common.vectortile

import app.openhikes.core.model.CARTO_ZOOM_OFFSET
import app.openhikes.core.model.TileAddress
import kotlin.math.hypot

/**
 * Builds the OpenHikes map's building names (from the extras' `building_names` layer) and house
 * numbers (from the basemap's `buildings` layer, `kind == "address"`, `addr_housenumber`), after
 * OpenStreetMap Carto's `addressing.mss` and iOS's `VectorTileBuildingNames` /
 * `VectorTileHouseNumbers`.
 *
 * Emitted as separate MVT layers inside the label tile so MapLibre places them below place names,
 * transit stations, and POI labels: house numbers and building names fill open space at high zooms
 * without ever crowding out places or trail landmarks.
 */
object OpenHikesAddressLabelComposer {
    const val LAYER_BUILDINGS = "buildings"
    const val LAYER_BUILDING_NAMES = "building_names"

    const val OUTPUT_BUILDING_NAMES = "building_names"
    const val OUTPUT_HOUSE_NUMBERS = "house_numbers"

    const val PROP_LABEL = OpenHikesLabelTileComposer.PROP_LABEL
    const val PROP_MIN_ZOOM = OpenHikesLabelTileComposer.PROP_MIN_ZOOM
    const val PROP_MAX_ZOOM = OpenHikesLabelTileComposer.PROP_MAX_ZOOM
    const val PROP_SORT = OpenHikesLabelTileComposer.PROP_SORT

    const val KEY_ADDR_HOUSENUMBER = "addr_housenumber"
    const val KEY_KIND = "kind"
    const val KEY_AREA = "area"
    const val KIND_ADDRESS = "address"

    /** Carto writes house numbers from zoom 17. */
    const val HOUSE_NUMBER_MIN_ZOOM = 17 - CARTO_ZOOM_OFFSET

    /** Carto writes large building names from zoom 14 and every named building from zoom 17. */
    const val BUILDING_NAME_MIN_ZOOM = 14 - CARTO_ZOOM_OFFSET
    const val BUILDING_NAME_EVERY_ZOOM = 17 - CARTO_ZOOM_OFFSET
    const val BUILDING_MIN_PIXELS = 3000.0

    /**
     * How near a same-named POI label takes over a building's own name, in map dp.
     * Matches iOS `VectorTileBuildingNames.reach` at the same ground scale.
     */
    const val DEDUP_REACH_DP = 48.0

    private const val MAP_TILE_DP = 512.0
    private const val LONGEST_UNSHORTENED = 10
    private val LIST_SEPARATORS = charArrayOf(',', ';')

    /**
     * Shortens a list of house numbers longer than 10 characters with more than two parts and a
     * single separator (`,` or `;`) to `first…\u2060last`, matching Carto's `carto_shorten_list` and
     * iOS's `VectorTileHouseNumbers.shortened`.
     */
    fun shortenHouseNumber(raw: String): String {
        val trimmed = raw.trim()
        val separator = LIST_SEPARATORS.singleOrNull { it in trimmed }
        val parts = if (trimmed.length > LONGEST_UNSHORTENED && separator != null) {
            trimmed.split(separator)
        } else {
            emptyList()
        }
        val first = parts.firstOrNull()?.trim().orEmpty()
        val last = parts.lastOrNull()?.trim().orEmpty()
        return if (parts.size > 2 && first.isNotEmpty() && last.isNotEmpty()) {
            "$first\u2026\u2060$last"
        } else {
            trimmed
        }
    }

    /**
     * First zoom in `[BUILDING_NAME_MIN_ZOOM, BUILDING_NAME_EVERY_ZOOM]` at which a building with
     * world-tile [area] exceeds [BUILDING_MIN_PIXELS] square pixels (`area * 4^cartoZoom > 3000`).
     */
    fun buildingNameMinZoom(area: Double?): Int {
        if (area == null || !area.isFinite() || area <= 0.0) return BUILDING_NAME_EVERY_ZOOM
        // Test the three possible thresholds directly. Equality still belongs to the next zoom.
        return (BUILDING_NAME_MIN_ZOOM until BUILDING_NAME_EVERY_ZOOM).firstOrNull { zoom ->
            Math.scalb(area, 2 * (zoom + CARTO_ZOOM_OFFSET)) > BUILDING_MIN_PIXELS
        } ?: BUILDING_NAME_EVERY_ZOOM
    }

    /** Extracts in-bounds `kind == "address"` points with `addr_housenumber` from basemap `buildings`. */
    fun houseNumbersLayer(buildings: MvtLayer?, targetExtent: Int): MvtLayer? {
        if (buildings == null) return null
        val scale = targetExtent.toDouble() / buildings.extent
        val features = buildings.features.flatMap { houseNumberFeatures(it, scale, targetExtent) }
        return features.takeIf { it.isNotEmpty() }?.let { MvtLayer(OUTPUT_HOUSE_NUMBERS, targetExtent, it) }
    }

    private fun houseNumberFeatures(feature: MvtFeature, scale: Double, targetExtent: Int): List<MvtFeature> {
        val isAddressPoint = feature.type == MvtGeometryType.POINT && feature.string(KEY_KIND) == KIND_ADDRESS
        val label = if (isAddressPoint) {
            feature.string(KEY_ADDR_HOUSENUMBER)?.takeIf { it.isNotBlank() }?.let(::shortenHouseNumber)
        } else {
            null
        }
        if (label.isNullOrEmpty()) return emptyList()
        return decodePoints(feature.geometry).mapNotNull { (rx, ry) ->
            val x = scaled(rx, scale)
            val y = scaled(ry, scale)
            if (x in 0 until targetExtent && y in 0 until targetExtent) {
                MvtFeature(
                    type = MvtGeometryType.POINT,
                    properties = mapOf(
                        PROP_LABEL to MvtValue.Text(label),
                        PROP_MIN_ZOOM to MvtValue.IntNum(HOUSE_NUMBER_MIN_ZOOM.toLong())
                    ),
                    geometry = encodePoint(x, y)
                )
            } else {
                null
            }
        }
    }

    /**
     * Extracts named buildings from extras `building_names`, computing area-based `min_zoom`,
     * sorting largest buildings first, and giving way to nearby same-named point labels only
     * within their zoom ranges. A building can need several ranges on the same overzoomed tile.
     */
    fun buildingNamesLayer(
        buildingNames: MvtLayer?,
        language: String,
        targetExtent: Int,
        extrasTile: TileAddress?,
        targetTile: TileAddress?,
        existingNamesByText: Map<String, List<NamedPoint>>
    ): MvtLayer? {
        val candidates = buildingNames?.let { layer ->
            collectBuildingCandidates(
                buildingNames = layer,
                language = language,
                targetExtent = targetExtent,
                extrasTile = extrasTile,
                targetTile = targetTile,
                existingNamesByText = existingNamesByText
            )
        }.orEmpty()
        return candidates.takeIf { it.isNotEmpty() }?.let { sorted ->
            val features = sorted.flatMapIndexed { index, candidate ->
                candidate.zooms.map { toBuildingNameFeature(index, candidate, it) }
            }
            MvtLayer(OUTPUT_BUILDING_NAMES, targetExtent, features)
        }
    }

    private fun collectBuildingCandidates(
        buildingNames: MvtLayer,
        language: String,
        targetExtent: Int,
        extrasTile: TileAddress?,
        targetTile: TileAddress?,
        existingNamesByText: Map<String, List<NamedPoint>>
    ): List<BuildingNameCandidate> {
        val reachUnits = DEDUP_REACH_DP * (targetExtent / MAP_TILE_DP)
        val candidates = buildingNames.features.flatMap { feature ->
            candidatesForFeature(
                feature = feature,
                language = language,
                sourceExtent = buildingNames.extent,
                targetExtent = targetExtent,
                extrasTile = extrasTile,
                targetTile = targetTile,
                existingNamesByText = existingNamesByText,
                reachUnits = reachUnits
            )
        }
        return candidates.sortedWith(
            compareByDescending<BuildingNameCandidate> { it.area }
                .thenBy { it.name }
                .thenBy { it.x }
                .thenBy { it.y }
        )
    }

    @Suppress("LongParameterList")
    private fun candidatesForFeature(
        feature: MvtFeature,
        language: String,
        sourceExtent: Int,
        targetExtent: Int,
        extrasTile: TileAddress?,
        targetTile: TileAddress?,
        existingNamesByText: Map<String, List<NamedPoint>>,
        reachUnits: Double
    ): List<BuildingNameCandidate> {
        val name = if (feature.type == MvtGeometryType.POINT) {
            OpenHikesLabelTileComposer.name(feature, language)
        } else {
            null
        } ?: return emptyList()
        val area = feature.number(KEY_AREA)?.takeIf { it.isFinite() && it >= 0.0 }
        val minZoom = buildingNameMinZoom(area)
        val areaScore = area ?: 0.0
        val existingPoints = existingNamesByText[name].orEmpty()
        return decodePoints(feature.geometry).mapNotNull { (rx, ry) ->
            val (x, y) = projectPoint(rx, ry, sourceExtent, targetExtent, extrasTile, targetTile)
                ?: return@mapNotNull null
            if (x !in 0 until targetExtent || y !in 0 until targetExtent) return@mapNotNull null
            val nearby = existingPoints.filter { hypot((it.x - x).toDouble(), (it.y - y).toDouble()) <= reachUnits }
            val zooms = uncoveredZooms(minZoom, nearby)
            zooms.takeIf { it.isNotEmpty() }?.let { BuildingNameCandidate(name, it, areaScore, x, y) }
        }
    }

    private fun uncoveredZooms(minZoom: Int, points: List<NamedPoint>): List<IntRange> = buildList {
        var start = minZoom
        for (point in points.sortedBy { it.minZoom }) {
            if (start < point.minZoom) add(start until point.minZoom)
            start = maxOf(start, point.maxZoom)
        }
        if (start < OpenHikesLabelCategory.NO_LAST_ZOOM) add(start until OpenHikesLabelCategory.NO_LAST_ZOOM)
    }

    private fun toBuildingNameFeature(index: Int, candidate: BuildingNameCandidate, zooms: IntRange): MvtFeature =
        MvtFeature(
            type = MvtGeometryType.POINT,
            properties = mapOf(
                PROP_LABEL to MvtValue.Text(candidate.name),
                PROP_MIN_ZOOM to MvtValue.IntNum(zooms.first.toLong()),
                PROP_MAX_ZOOM to MvtValue.IntNum(zooms.last + 1L),
                PROP_SORT to MvtValue.IntNum(index.toLong())
            ),
            geometry = encodePoint(candidate.x, candidate.y)
        )

    /** A point label on the same tile, visible at [minZoom] and hidden from [maxZoom]. */
    data class NamedPoint(
        val x: Int,
        val y: Int,
        val minZoom: Int,
        val maxZoom: Int = OpenHikesLabelCategory.NO_LAST_ZOOM
    )

    private data class BuildingNameCandidate(
        val name: String,
        val zooms: List<IntRange>,
        val area: Double,
        val x: Int,
        val y: Int
    )

    private fun projectPoint(
        x: Int,
        y: Int,
        sourceExtent: Int,
        targetExtent: Int,
        extrasTile: TileAddress?,
        targetTile: TileAddress?
    ): Pair<Int, Int>? = when {
        extrasTile == null || targetTile == null || extrasTile == targetTile -> {
            val scale = targetExtent.toDouble() / sourceExtent
            scaled(x, scale) to scaled(y, scale)
        }
        targetTile.z <= extrasTile.z -> null
        else -> {
            val factor = (1L shl (targetTile.z - extrasTile.z)).toDouble()
            val worldX = (extrasTile.x + x.toDouble() / sourceExtent) * factor - targetTile.x
            val worldY = (extrasTile.y + y.toDouble() / sourceExtent) * factor - targetTile.y
            if (inUnitSquare(worldX, worldY)) {
                (worldX * targetExtent).toInt() to (worldY * targetExtent).toInt()
            } else {
                null
            }
        }
    }
}

private const val ADDRESS_MOVE_TO = 1

private fun inUnitSquare(x: Double, y: Double): Boolean = x in 0.0..<1.0 && y in 0.0..<1.0

private fun scaled(value: Int, scale: Double): Int = if (scale == 1.0) value else (value * scale).toInt()

private fun decodePoints(geometry: IntArray): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>(1)
    MvtGeometryCodec.walk(geometry) { command, x, y -> if (command == ADDRESS_MOVE_TO) out += x to y }
    return out
}

private fun encodePoint(x: Int, y: Int): IntArray =
    intArrayOf(MvtGeometryCodec.command(ADDRESS_MOVE_TO, 1), zigZagEncode(x), zigZagEncode(y))

private fun zigZagEncode(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
