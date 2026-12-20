package app.openhikes.core.common.vectortile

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
    const val HOUSE_NUMBER_MIN_ZOOM = 17

    /** Carto writes large building names from zoom 14 and every named building from zoom 17. */
    const val BUILDING_NAME_MIN_ZOOM = 14
    const val BUILDING_NAME_EVERY_ZOOM = 17
    const val BUILDING_MIN_PIXELS = 3000.0

    /**
     * How near a same-named POI label takes over a building's own name, from the zoom the POI's is
     * written at, in style-tile pixels (256px tile): matches iOS `VectorTileBuildingNames.reach`.
     */
    const val DEDUP_REACH_STYLE_PX = 48.0

    private const val STYLE_TILE_PX = 256.0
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
     * world-tile [area] exceeds [BUILDING_MIN_PIXELS] square pixels (`area * 4^z > 3000`).
     */
    fun buildingNameMinZoom(area: Double?): Int {
        if (area == null || !area.isFinite() || area <= 0.0) return BUILDING_NAME_EVERY_ZOOM
        // Test the three possible thresholds directly. Equality still belongs to the next zoom.
        for (zoom in BUILDING_NAME_MIN_ZOOM until BUILDING_NAME_EVERY_ZOOM) {
            if (Math.scalb(area, 2 * zoom) > BUILDING_MIN_PIXELS) return zoom
        }
        return BUILDING_NAME_EVERY_ZOOM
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
     * sorting largest buildings first, and giving way to a same-named point label near it from
     * the zoom that label is written at: where the building's name is written first, it stays
     * until then (`max_zoom`), so the building is never left unnamed in between.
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
            MvtLayer(OUTPUT_BUILDING_NAMES, targetExtent, sorted.mapIndexed(::toBuildingNameFeature))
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
        val reachUnits = DEDUP_REACH_STYLE_PX * (targetExtent / STYLE_TILE_PX)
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
        val area = feature.numberValue(KEY_AREA)?.takeIf { it.isFinite() && it >= 0.0 }
        val minZoom = buildingNameMinZoom(area)
        val areaScore = area ?: 0.0
        val existingPoints = existingNamesByText[name].orEmpty()
        return decodePoints(feature.geometry).mapNotNull { (rx, ry) ->
            val (x, y) = projectPoint(rx, ry, sourceExtent, targetExtent, extrasTile, targetTile)
                ?: return@mapNotNull null
            val inBounds = x in 0 until targetExtent && y in 0 until targetExtent
            val replacedFrom = existingPoints
                .filter { hypot((it.x - x).toDouble(), (it.y - y).toDouble()) <= reachUnits }
                .minOfOrNull { it.minZoom }
                ?: OpenHikesLabelCategory.NO_LAST_ZOOM
            if (inBounds && replacedFrom > minZoom) {
                BuildingNameCandidate(
                    name = name,
                    minZoom = minZoom,
                    maxZoom = replacedFrom,
                    area = areaScore,
                    x = x,
                    y = y
                )
            } else {
                null
            }
        }
    }

    private fun toBuildingNameFeature(index: Int, candidate: BuildingNameCandidate): MvtFeature = MvtFeature(
        type = MvtGeometryType.POINT,
        properties = mapOf(
            PROP_LABEL to MvtValue.Text(candidate.name),
            PROP_MIN_ZOOM to MvtValue.IntNum(candidate.minZoom.toLong()),
            PROP_MAX_ZOOM to MvtValue.IntNum(candidate.maxZoom.toLong()),
            PROP_SORT to MvtValue.IntNum(index.toLong())
        ),
        geometry = encodePoint(candidate.x, candidate.y)
    )

    /** A point label already written in the tile, and the first zoom it is written at. */
    data class NamedPoint(val x: Int, val y: Int, val minZoom: Int)

    private data class BuildingNameCandidate(
        val name: String,
        val minZoom: Int,
        val maxZoom: Int,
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

private fun MvtFeature.numberValue(key: String): Double? = when (val value = properties[key]) {
    is MvtValue.DoubleNum -> value.value
    is MvtValue.FloatNum -> value.value.toDouble()
    is MvtValue.IntNum -> value.value.toDouble()
    is MvtValue.UintNum -> value.value.toDouble()
    is MvtValue.SintNum -> value.value.toDouble()
    else -> null
}
