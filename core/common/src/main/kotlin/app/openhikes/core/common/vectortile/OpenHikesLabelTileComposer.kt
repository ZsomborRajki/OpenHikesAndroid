package app.openhikes.core.common.vectortile

import app.openhikes.core.common.BoundedText
import app.openhikes.core.model.MapNameLanguage
import app.openhikes.core.model.TileAddress
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln

/**
 * What a name on the OpenHikes map names, in order of importance: where two names would overlap,
 * the one earlier here keeps its room. Places come first, as on OpenStreetMap Carto and iOS's
 * `VectorTileLabelStyle.Category`; then the summits, huts and water a hiker steers by; then the
 * smaller places and landmarks.
 *
 * [firstZoom] is the map zoom the name is written from at the earliest; the archive's own
 * `min_zoom`, where it gives one, can hold it back further. A country's or a region's name is
 * written only below its [lastZoom], so it does not stand over a valley. [showsHeight] marks the
 * points whose height is written under their name, as Carto writes a summit's, a pass's or a hut's.
 */
enum class OpenHikesLabelCategory(
    val key: String,
    val firstZoom: Int,
    val showsHeight: Boolean = false,
    val lastZoom: Int = NO_LAST_ZOOM
) {
    COUNTRY("country", firstZoom = 2, lastZoom = 7),
    REGION("region", firstZoom = 5, lastZoom = 9),
    CITY("city", firstZoom = 4),
    TOWN("town", firstZoom = 7),
    VILLAGE("village", firstZoom = 10),
    STATION("station", firstZoom = 14),
    PEAK("peak", firstZoom = 11, showsHeight = true),
    HUT("hut", firstZoom = 13, showsHeight = true),
    WATER("water", firstZoom = 8),
    GLACIER("glacier", firstZoom = 11),
    SADDLE("saddle", firstZoom = 13, showsHeight = true),
    SUBURB("suburb", firstZoom = 12),
    HAMLET("hamlet", firstZoom = 13),
    PARK("park", firstZoom = 14),
    MEDICAL("medical", firstZoom = 15),
    VIEWPOINT("viewpoint", firstZoom = 14),
    LODGING("lodging", firstZoom = 15),
    SHELTER("shelter", firstZoom = 15, showsHeight = true),
    NEIGHBORHOOD("neighborhood", firstZoom = 14),
    DWELLING("dwelling", firstZoom = 14),
    LOCALITY("locality", firstZoom = 15),
    BUS_STOP("bus_stop", firstZoom = 16),
    FOOD("food", firstZoom = 16),
    PARKING("parking", firstZoom = 16);

    companion object {
        /** The [lastZoom] of a name written at every zoom from its first. */
        const val NO_LAST_ZOOM = 99

        /** The category of a basemap `places` point, or `null` for one not named on the map. */
        fun place(kind: String?, detail: String?): OpenHikesLabelCategory? = when {
            kind == "country" -> COUNTRY
            kind == "region" -> REGION
            detail == "city" -> CITY
            detail == "town" -> TOWN
            detail == "village" -> VILLAGE
            detail == "suburb" || detail == "quarter" -> SUBURB
            kind == "neighbourhood" || detail == "neighbourhood" -> NEIGHBORHOOD
            kind == "locality" -> locality(detail)
            else -> null
        }

        private fun locality(detail: String?): OpenHikesLabelCategory = when (detail) {
            "isolated_dwelling", "farm" -> DWELLING
            "locality" -> LOCALITY
            else -> HAMLET
        }

        private val POI_CATEGORY_BY_KIND: Map<String, OpenHikesLabelCategory> = buildMap {
            listOf("peak", "volcano").forEach { put(it, PEAK) }
            listOf("saddle", "mountain_pass").forEach { put(it, SADDLE) }
            listOf("alpine_hut", "wilderness_hut").forEach { put(it, HUT) }
            put("shelter", SHELTER)
            put("viewpoint", VIEWPOINT)
            listOf("water", "bay", "strait").forEach { put(it, WATER) }
            put("glacier", GLACIER)
            listOf("station", "halt", "tram_stop", "bus_station", "ferry_terminal").forEach { put(it, STATION) }
            listOf("bus_stop", "subway_entrance").forEach { put(it, BUS_STOP) }
            listOf("hospital", "clinic", "doctors", "pharmacy").forEach { put(it, MEDICAL) }
            listOf("hotel", "hostel", "guest_house", "motel", "chalet", "camp_site", "caravan_site")
                .forEach { put(it, LODGING) }
            listOf("restaurant", "cafe", "pub", "bar", "fast_food", "biergarten").forEach { put(it, FOOD) }
            put("parking", PARKING)
            listOf(
                "park",
                "garden",
                "recreation_ground",
                "forest",
                "wood",
                "meadow",
                "scrub",
                "heath",
                "wetland",
                "nature_reserve",
                "national_park",
                "protected_area",
                "beach",
                "cemetery",
                "golf_course"
            ).forEach { put(it, PARK) }
        }

        /** The category of a `pois` point named on the map, or `null` for one drawn by icon alone. */
        fun poi(kind: String?): OpenHikesLabelCategory? = kind?.let(POI_CATEGORY_BY_KIND::get)

        /**
         * The category of a basemap `water` point, where the archive puts a lake's, a reservoir's or
         * a bay's name, or `null` for a river's or a canal's, whose name belongs along its line.
         */
        fun water(kind: String?, detail: String?): OpenHikesLabelCategory? = when (kind) {
            "bay", "strait", "lake", "basin", "dock" -> WATER
            "water" -> if (detail in OpenHikesWaterTileComposer.WATERWAY_KINDS) null else WATER
            else -> null
        }
    }
}

/**
 * Builds the OpenHikes map's names from one basemap tile and, where there is one, the extras tile
 * over it: one point for each town, lake, summit, pass, hut and viewpoint worth naming, in a single
 * [OUTPUT_LAYER] MapLibre writes from with no further lookups.
 *
 * - Each name is in the app's language where OpenStreetMap has it ([MapNameLanguage]) and the local
 *   one where it does not; a point with neither is left out, unless it is a summit with a height,
 *   which is written alone.
 * - Heights are written by the caller's `heightText`, in the hiker's units and locale.
 * - The extras file a mountain hut as a hut where the basemap may call it a restaurant or a hotel.
 *   Where the extras give a hut, the basemap's point of the same name at the same spot is left
 *   out, as iOS's `VectorTilePoints.Superseded` leaves it, so the hut is named once. A lake's
 *   name, which the basemap can give twice, is written once a tile.
 * - [PROP_MIN_ZOOM] is the first zoom the name is written at, [PROP_MAX_ZOOM] the zoom it is
 *   written below, and [PROP_SORT] its importance, lower
 *   first: its category's place in [OpenHikesLabelCategory], then a higher summit or a bigger place
 *   before a lower or smaller one.
 *
 * The same tile carries the names and numbers written along the basemap's roads and paths
 * ([OpenHikesLineLabelComposer]), so the basemap tile is read and decoded once for both, and the
 * names along the edges of the extras' protected areas ([OpenHikesAreaEdgeComposer]) where the
 * extras tile is [tile]'s own.
 */
object OpenHikesLabelTileComposer {
    const val OUTPUT_LAYER = "labels"
    const val PROP_LABEL = "label"
    const val PROP_CATEGORY = "category"
    const val PROP_MIN_ZOOM = "min_zoom"
    const val PROP_MAX_ZOOM = "max_zoom"
    const val PROP_SORT = "sort"

    private const val LAYER_PLACES = "places"
    private const val LAYER_POIS = "pois"
    private const val LAYER_WATER = "water"
    private const val KEY_NAME = "name"
    private const val KEY_KIND = "kind"
    private const val KEY_DETAIL = "kind_detail"
    private const val KEY_MIN_ZOOM = "min_zoom"
    private const val KEY_SORT_KEY = "sort_key"
    private const val KEY_POPULATION_RANK = "population_rank"
    private const val KEY_ELEVATION = "elevation"

    /** The longest name written, in extended grapheme clusters: longer than any real place's. */
    const val MAX_NAME_CHARACTERS = 96
    private const val UTF8_BYTES_PER_CHARACTER = 4

    /** How far apart, in a 4096-unit tile, the basemap's and the extras' points of one hut stand. */
    private const val SAME_SPOT_UNITS = 16.0

    /** The room [PROP_SORT] leaves each category for its own order. */
    private const val CATEGORY_STRIDE = 10.0
    private const val WITHIN_CATEGORY_SPAN = 9.0
    private const val SORT_KEY_SCALE = 1e7
    private const val ELEVATION_SCALE = 10_000.0
    private const val ZOOM_AND_RANK_SCALE = 20.0

    private const val HOSPITAL_FIRST_ZOOM = 14
    private const val PARK_LARGE_MIN_ZOOM = 10
    private const val PARK_MIN_PIXELS = 3000.0
    private val LN_4 = ln(4.0)

    private val BASEMAP_LAYERS = setOf(
        LAYER_PLACES,
        LAYER_POIS,
        LAYER_WATER,
        OpenHikesLineLabelComposer.LAYER_ROADS,
        OpenHikesAddressLabelComposer.LAYER_BUILDINGS
    )

    private fun readKeys(language: String): Set<String> = setOf(
        KEY_NAME,
        MapNameLanguage.nameKey(language),
        KEY_KIND,
        KEY_DETAIL,
        KEY_MIN_ZOOM,
        KEY_SORT_KEY,
        KEY_POPULATION_RANK,
        KEY_ELEVATION,
        OpenHikesLineLabelComposer.KEY_REF,
        OpenHikesAreaEdgeComposer.KEY_AREA,
        OpenHikesAddressLabelComposer.KEY_ADDR_HOUSENUMBER
    )

    fun compose(
        basemapBytes: ByteArray,
        extrasBytes: ByteArray?,
        language: String,
        heightText: (meters: Double) -> String,
        extrasTile: TileAddress? = null,
        targetTile: TileAddress? = null,
        tile: TileAddress? = null
    ): ByteArray {
        val keys = readKeys(language)
        val basemap = decode(basemapBytes, BASEMAP_LAYERS, keys)
        // Projected from a shallower extras tile, an area's cut lies inside this tile: no edges then,
        // and none below the zoom they are named from, so the areas, large far out, are not read.
        val edgeTile = tile?.takeIf { extrasTile == targetTile && it.z >= OpenHikesAreaEdgeComposer.FIRST_ZOOM }
        val extrasLayers = setOfNotNull(
            LAYER_POIS,
            OpenHikesAddressLabelComposer.LAYER_BUILDING_NAMES,
            OpenHikesAreaEdgeComposer.LAYER_PROTECTED_AREAS.takeIf { edgeTile != null }
        )
        val extras = extrasBytes?.let { decode(it, extrasLayers, keys) }
        val extent = basemap?.layers?.values?.firstOrNull()?.extent ?: MapboxVectorTile.DEFAULT_EXTENT
        val projection = ExtrasProjection(extrasTile = extrasTile, targetTile = targetTile, targetExtent = extent)

        val extraPois = extras?.layers?.get(LAYER_POIS)?.let { extraPoiLabels(it, projection, language, heightText) }
            .orEmpty()
        val extrasByName = extraPois.filter { it.name != null }.groupBy { it.name }
        // A point in the tile's buffer is the neighboring tile's to name: MapLibre places no
        // name outside its own tile, so keeping one here could only cost a lake its one name.
        val base = basemap?.let { basemapLabels(it, extent, language, heightText) }.orEmpty()
            .filter { it.x in 0 until extent && it.y in 0 until extent }
        val unsuperseded = base.filterNot { label -> extrasByName[label.name]?.any { it.sameThingAs(label) } == true }

        val namedWater = HashSet<String>()
        val labels = (extraPois + unsuperseded)
            .sortedWith(compareBy<Label> { it.sort }.thenBy { it.text }.thenBy { it.x }.thenBy { it.y })
            .filter { it.category != OpenHikesLabelCategory.WATER || namedWater.add(it.text) }
        val lineLayers = OpenHikesLineLabelComposer.layers(
            roads = basemap?.layers?.get(OpenHikesLineLabelComposer.LAYER_ROADS),
            language = language,
            water = basemap?.layers?.get(LAYER_WATER)
        )
        val pointLayer = labels.takeIf { it.isNotEmpty() }?.let { pointLayer(it, extent) }
        val areaEdges = edgeTile?.let { composed ->
            OpenHikesAreaEdgeComposer.layer(
                protectedAreas = extras?.layers?.get(OpenHikesAreaEdgeComposer.LAYER_PROTECTED_AREAS),
                tile = composed,
                extent = extent,
                language = language
            )
        }
        val namesByText = labels.mapNotNull { label ->
            label.name?.let { it to OpenHikesAddressLabelComposer.NamedPoint(label.x, label.y, label.minZoom) }
        }.groupBy({ it.first }, { it.second })
        val buildingNames = OpenHikesAddressLabelComposer.buildingNamesLayer(
            buildingNames = extras?.layers?.get(OpenHikesAddressLabelComposer.LAYER_BUILDING_NAMES),
            language = language,
            targetExtent = extent,
            extrasTile = extrasTile,
            targetTile = targetTile,
            existingNamesByText = namesByText
        )
        val houseNumbers = OpenHikesAddressLabelComposer.houseNumbersLayer(
            buildings = basemap?.layers?.get(OpenHikesAddressLabelComposer.LAYER_BUILDINGS),
            targetExtent = extent
        )
        val layers = listOfNotNull(pointLayer) + lineLayers + listOfNotNull(areaEdges, buildingNames, houseNumbers)
        return if (layers.isEmpty()) {
            ByteArray(0)
        } else {
            MapboxVectorTile.encode(MapboxVectorTile(layers.associateBy { it.name }))
        }
    }

    /**
     * The name a feature is written with in [language], or its local name, or `null`, cut to
     * [MAX_NAME_CHARACTERS] whole characters so no archive's name can stall MapLibre's text layout.
     */
    fun name(feature: MvtFeature, language: String): String? {
        val raw = feature.string(MapNameLanguage.nameKey(language))?.takeIf { it.isNotBlank() }
            ?: feature.string(KEY_NAME)?.takeIf { it.isNotBlank() }
        return BoundedText.bounded(raw, MAX_NAME_CHARACTERS, MAX_NAME_CHARACTERS * UTF8_BYTES_PER_CHARACTER)
    }

    private class Label(
        val category: OpenHikesLabelCategory,
        val text: String,
        val name: String?,
        val minZoom: Int,
        val sort: Double,
        val x: Int,
        val y: Int
    ) {
        fun sameThingAs(other: Label): Boolean = name != null &&
            name == other.name &&
            abs(x - other.x) <= SAME_SPOT_UNITS &&
            abs(y - other.y) <= SAME_SPOT_UNITS
    }

    private fun basemapLabels(
        tile: MapboxVectorTile,
        extent: Int,
        language: String,
        heightText: (Double) -> String
    ): List<Label> {
        val out = ArrayList<Label>()
        for ((layerName, layer) in tile.layers) {
            if (layerName == OpenHikesLineLabelComposer.LAYER_ROADS ||
                layerName == OpenHikesAddressLabelComposer.LAYER_BUILDINGS
            ) {
                continue
            }
            val scale = extent.toDouble() / layer.extent
            for (feature in layer.features.filter { it.type == MvtGeometryType.POINT }) {
                val kind = feature.string(KEY_KIND)
                val category = when (layerName) {
                    LAYER_PLACES -> OpenHikesLabelCategory.place(kind, feature.string(KEY_DETAIL))
                    LAYER_WATER -> OpenHikesLabelCategory.water(kind, feature.string(KEY_DETAIL))
                    else -> OpenHikesLabelCategory.poi(kind)
                } ?: continue
                val points = decodePoints(feature.geometry).map { (x, y) -> scaled(x, scale) to scaled(y, scale) }
                out += labelsFor(feature, category, points, language, heightText)
            }
        }
        return out
    }

    private fun extraPoiLabels(
        layer: MvtLayer,
        projection: ExtrasProjection,
        language: String,
        heightText: (Double) -> String
    ): List<Label> = layer.features.flatMap { feature ->
        val category = OpenHikesLabelCategory.poi(feature.string(KEY_KIND))
        if (feature.type != MvtGeometryType.POINT || category == null) {
            emptyList()
        } else {
            val points = decodePoints(feature.geometry).mapNotNull { (x, y) -> projection.project(x, y, layer.extent) }
            labelsFor(feature, category, points, language, heightText)
        }
    }

    private fun labelsFor(
        feature: MvtFeature,
        category: OpenHikesLabelCategory,
        points: List<Pair<Int, Int>>,
        language: String,
        heightText: (Double) -> String
    ): List<Label> {
        val name = name(feature, language)
        val elevation = feature.number(KEY_ELEVATION)?.takeIf { category.showsHeight && it.isFinite() }
        val height = elevation?.let(heightText)
        val text = when {
            name != null && height != null -> "$name\n$height"
            name != null -> name
            category == OpenHikesLabelCategory.PEAK && height != null -> height
            else -> null
        } ?: return emptyList()
        val minZoom = resolvedMinZoom(feature, category)
        val sort = category.ordinal * CATEGORY_STRIDE + withinCategory(feature, category, elevation)
        return points.map { (x, y) -> Label(category, text, name, minZoom, sort, x, y) }
    }

    private fun resolvedMinZoom(feature: MvtFeature, category: OpenHikesLabelCategory): Int {
        val archiveMinZoom = feature.number(KEY_MIN_ZOOM)?.takeIf { it.isFinite() }?.let { floor(it).toInt() }
        val baseFirstZoom = when {
            category == OpenHikesLabelCategory.MEDICAL && feature.string(KEY_KIND) == "hospital" -> HOSPITAL_FIRST_ZOOM
            category == OpenHikesLabelCategory.PARK -> {
                val area = feature.number(OpenHikesAreaEdgeComposer.KEY_AREA)?.takeIf { it.isFinite() && it > 0.0 }
                if (area != null) {
                    ceil(ln(PARK_MIN_PIXELS / area) / LN_4).toInt().coerceIn(PARK_LARGE_MIN_ZOOM, category.firstZoom)
                } else {
                    category.firstZoom
                }
            }
            else -> category.firstZoom
        }
        return maxOf(baseFirstZoom, archiveMinZoom ?: 0)
    }

    /** A value in `[0, 9]`, lower first: a higher summit, then a bigger place, first. */
    private fun withinCategory(feature: MvtFeature, category: OpenHikesLabelCategory, elevation: Double?): Double {
        val byHeight = category == OpenHikesLabelCategory.PEAK || category == OpenHikesLabelCategory.SADDLE
        val raw = if (byHeight) {
            1.0 - (elevation ?: 0.0).coerceIn(0.0, ELEVATION_SCALE) / ELEVATION_SCALE
        } else {
            feature.number(KEY_SORT_KEY)?.let { it.coerceIn(0.0, SORT_KEY_SCALE) / SORT_KEY_SCALE }
                ?: feature.number(KEY_POPULATION_RANK)?.let {
                    1.0 - it.coerceIn(0.0, ZOOM_AND_RANK_SCALE) / ZOOM_AND_RANK_SCALE
                }
                ?: feature.number(KEY_MIN_ZOOM)?.let { it.coerceIn(0.0, ZOOM_AND_RANK_SCALE) / ZOOM_AND_RANK_SCALE }
                ?: 1.0
        }
        return raw * WITHIN_CATEGORY_SPAN
    }

    private fun decode(bytes: ByteArray, layers: Set<String>, keys: Set<String>): MapboxVectorTile? =
        if (bytes.isEmpty()) {
            null
        } else {
            runCatching { MapboxVectorTile.decode(bytes, layerNames = layers, propertyKeys = keys) }.getOrNull()
        }

    private fun pointLayer(labels: List<Label>, extent: Int): MvtLayer {
        val features = labels.map { label ->
            MvtFeature(
                type = MvtGeometryType.POINT,
                properties = mapOf(
                    PROP_LABEL to MvtValue.Text(label.text),
                    PROP_CATEGORY to MvtValue.Text(label.category.key),
                    PROP_MIN_ZOOM to MvtValue.IntNum(label.minZoom.toLong()),
                    PROP_MAX_ZOOM to MvtValue.IntNum(label.category.lastZoom.toLong()),
                    PROP_SORT to MvtValue.DoubleNum(label.sort)
                ),
                geometry = encodePoint(label.x, label.y)
            )
        }
        return MvtLayer(name = OUTPUT_LAYER, extent = extent, features = features)
    }

    /**
     * Places the extras' points on the target tile. Where the map is deeper than the extras go, the
     * extras tile is an ancestor of the target, and its points outside the target belong to another
     * tile.
     */
    private class ExtrasProjection(val extrasTile: TileAddress?, val targetTile: TileAddress?, val targetExtent: Int) {
        fun project(x: Int, y: Int, sourceExtent: Int): Pair<Int, Int>? {
            val parent = extrasTile
            val target = targetTile
            return when {
                parent == null || target == null || parent == target -> {
                    val scale = targetExtent.toDouble() / sourceExtent
                    scaled(x, scale) to scaled(y, scale)
                }
                target.z <= parent.z -> null
                else -> fromAncestor(parent, target, x.toDouble() / sourceExtent, y.toDouble() / sourceExtent)
            }
        }

        private fun fromAncestor(parent: TileAddress, target: TileAddress, x: Double, y: Double): Pair<Int, Int>? {
            val factor = (1L shl (target.z - parent.z)).toDouble()
            val worldX = (parent.x + x) * factor - target.x
            val worldY = (parent.y + y) * factor - target.y
            val inside = worldX >= 0.0 && worldX < 1.0 && worldY >= 0.0 && worldY < 1.0
            return if (inside) (worldX * targetExtent).toInt() to (worldY * targetExtent).toInt() else null
        }
    }
}

private const val MOVE_TO = 1

private fun scaled(value: Int, scale: Double): Int = if (scale == 1.0) value else (value * scale).toInt()

/** The points of a `POINT` feature's geometry, in tile units. */
private fun decodePoints(geometry: IntArray): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>(1)
    MvtGeometryCodec.walk(geometry) { command, x, y -> if (command == MOVE_TO) out += x to y }
    return out
}

private fun encodePoint(x: Int, y: Int): IntArray =
    intArrayOf(MvtGeometryCodec.command(MOVE_TO, 1), zigZagEncode(x), zigZagEncode(y))

private fun zigZagEncode(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)

private fun MvtFeature.number(key: String): Double? = when (val value = properties[key]) {
    is MvtValue.DoubleNum -> value.value
    is MvtValue.FloatNum -> value.value.toDouble()
    is MvtValue.IntNum -> value.value.toDouble()
    is MvtValue.UintNum -> value.value.toDouble()
    is MvtValue.SintNum -> value.value.toDouble()
    else -> null
}
