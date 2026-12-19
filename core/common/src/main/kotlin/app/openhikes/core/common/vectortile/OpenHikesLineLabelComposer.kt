package app.openhikes.core.common.vectortile

import app.openhikes.core.common.BoundedText

/**
 * What a name written along a line names, in order of importance: where two would overlap, the one
 * earlier here keeps its room. The order and first zooms are iOS's `VectorTileLabelStyle.LineCategory`,
 * after OpenStreetMap Carto: a main road's name from zoom 13, a tertiary road's from 14, and a
 * street's, a path's and the numbers written along minor roads and tracks from 15.
 */
enum class OpenHikesLineLabelCategory(val key: String, val firstZoom: Int) {
    MAJOR_ROAD("major_road", firstZoom = 13),
    TERTIARY_ROAD("tertiary_road", firstZoom = 14),
    MINOR_ROAD("minor_road", firstZoom = 15),

    /** A residential or an unclassified road's number, written along it as Carto writes it. */
    MINOR_ROAD_NUMBER("minor_road_number", firstZoom = 15),
    PATH("path", firstZoom = 15),

    /** A track's number, mostly a forest road's. */
    TRACK_NUMBER("track_number", firstZoom = 15),
    RIVER("river", firstZoom = 13),
    CANAL("canal", firstZoom = 14),
    STREAM("stream", firstZoom = 15);

    companion object {
        /**
         * The category of a basemap `roads` line's name, or `null` for one not named along its line:
         * a railway, a lift, a ferry, a platform. A pedestrian street and a living street are streets,
         * though the archive files them with the paths and the others.
         */
        fun name(kind: String?, detail: String?): OpenHikesLineLabelCategory? = when (kind) {
            "highway" -> MAJOR_ROAD
            "major_road" -> if (detail?.startsWith("tertiary") == true) TERTIARY_ROAD else MAJOR_ROAD
            "minor_road" -> MINOR_ROAD
            "path" -> when (detail) {
                "pedestrian" -> MINOR_ROAD
                in UNNAMED_PATH_DETAILS -> null
                else -> PATH
            }
            "other" -> if (detail == "living_street") MINOR_ROAD else null
            else -> null
        }

        /**
         * The category of a basemap `water` line's name (river, canal, stream, drain, ditch), or
         * `null` for non-waterway lines.
         */
        fun waterway(kind: String?, detail: String?): OpenHikesLineLabelCategory? {
            val resolved = when {
                kind in OpenHikesWaterTileComposer.WATERWAY_KINDS -> kind
                detail in OpenHikesWaterTileComposer.WATERWAY_KINDS -> detail
                else -> null
            }
            return when (resolved) {
                "river" -> RIVER
                "canal" -> CANAL
                "stream", "drain", "ditch" -> STREAM
                else -> null
            }
        }

        /**
         * The category a road's number is written along it under, for the roads Carto numbers so
         * rather than with a plate: a residential or an unclassified road, and a track.
         */
        fun number(kind: String?, detail: String?): OpenHikesLineLabelCategory? = when {
            kind == "minor_road" && (detail == "residential" || detail == "unclassified") -> MINOR_ROAD_NUMBER
            kind == "path" && detail == "track" -> TRACK_NUMBER
            else -> null
        }

        /**
         * The basemap's `path` details whose name is not written: a platform and a corridor, no way
         * a hiker walks along, and a sidewalk and a crossing, which OpenStreetMap names after the
         * street they belong to, so the street's own name would be written up to three times over.
         */
        private val UNNAMED_PATH_DETAILS = setOf("platform", "corridor", "sidewalk", "crossing")
    }
}

/**
 * The roads whose numbers stand in a plate on the road, most important first, from the zoom Carto
 * first shows each (iOS's `VectorTileShields.Road`): a motorway's from 10, a trunk or a primary
 * road's from 11, a secondary road's from 12 and a tertiary road's from 13. A link gets none.
 */
enum class OpenHikesNumberedRoad(val key: String, val firstZoom: Int) {
    MOTORWAY("motorway", firstZoom = 10),
    TRUNK("trunk", firstZoom = 11),
    PRIMARY("primary", firstZoom = 11),
    SECONDARY("secondary", firstZoom = 12),
    TERTIARY("tertiary", firstZoom = 13);

    companion object {
        fun of(kind: String?, detail: String?): OpenHikesNumberedRoad? = when (kind) {
            "highway" -> MOTORWAY.takeIf { detail == "motorway" }
            "major_road" -> entries.firstOrNull { it != MOTORWAY && it.key == detail }
            else -> null
        }
    }
}

/**
 * Builds the OpenHikes map's names and numbers along streets, roads and paths from one basemap
 * tile's `roads` layer, for MapLibre to write along each line:
 *
 * - [OUTPUT_LINE_LABELS]: each named line once, its name in the app's language where OpenStreetMap
 *   has it and its local name where not ([OpenHikesLabelTileComposer.name]), with its
 *   [OpenHikesLineLabelCategory] key, the zoom it is written from and its importance; and the
 *   numbers of minor roads and tracks, as Carto writes them along the line.
 * - [OUTPUT_ROAD_NUMBERS]: the numbers of main roads, for a plain plate on the road, each of a
 *   road's numbers on its own line of the plate ([roadNumbers]).
 *
 * The names come from the basemap alone. The extras' paths carry no names, so a path drawn from
 * the extras is named from the basemap's line under it, once. MapLibre joins a name's pieces that
 * meet end to end before placing it, as iOS's `VectorTileLineLabels.joined` does, so the archive's
 * short ways need not be joined here: the work is a copy per feature, no geometry cut or joined.
 */
object OpenHikesLineLabelComposer {
    const val OUTPUT_LINE_LABELS = "line_labels"
    const val OUTPUT_ROAD_NUMBERS = "road_numbers"

    const val PROP_LABEL = "label"
    const val PROP_CATEGORY = "category"
    const val PROP_ROAD = "road"
    const val PROP_MIN_ZOOM = "min_zoom"
    const val PROP_SORT = "sort"

    const val LAYER_ROADS = "roads"
    const val KEY_REF = "ref"
    private const val KEY_KIND = "kind"
    private const val KEY_DETAIL = "kind_detail"

    /** The most numbers on one plate, and the most characters in one, as Carto and iOS draw them. */
    const val MOST_NUMBERS = 4
    const val LONGEST_NUMBER = 11

    /**
     * The numbers a road's `ref` holds, as the data writes each, in its order: `"1;12"` is two.
     * None where Carto draws no plate, for more than [MOST_NUMBERS] or one longer than
     * [LONGEST_NUMBER] characters.
     */
    fun roadNumbers(ref: String?): List<String> {
        val numbers = ref.orEmpty().split(';').map(::oneLine).filter(String::isNotEmpty)
        val drawable = numbers.size <= MOST_NUMBERS && numbers.all { it.codePointCount(0, it.length) <= LONGEST_NUMBER }
        return if (drawable) numbers else emptyList()
    }

    /**
     * The first of a road's numbers, written along a minor road or a track, cut as a name is cut
     * ([OpenHikesLabelTileComposer.MAX_NAME_CHARACTERS]).
     */
    fun firstRoadNumber(ref: String?): String? = ref?.split(';')?.map(::oneLine)?.firstOrNull(String::isNotEmpty)
        ?.let { BoundedText.bounded(it, MAX_LABEL_CHARACTERS, MAX_LABEL_CHARACTERS * UTF8_BYTES_PER_CHARACTER) }

    /**
     * [text] on one line: a line break, a tab or another control character the archive's data
     * carries becomes a space, and runs of spaces one. MapLibre breaks a name at a line break, which
     * along a line would stack it over the street; a direction mark or a joiner is kept.
     */
    fun oneLine(text: String): String = buildString(text.length) {
        var pendingSpace = false
        for (char in text) {
            if (char.isISOControl() || char.isWhitespace()) {
                pendingSpace = isNotEmpty()
            } else {
                if (pendingSpace) append(' ')
                pendingSpace = false
                append(char)
            }
        }
    }

    private const val MAX_LABEL_CHARACTERS = OpenHikesLabelTileComposer.MAX_NAME_CHARACTERS
    private const val UTF8_BYTES_PER_CHARACTER = 4

    /**
     * The output layers built from [roads] and optional [water] lines in a basemap tile; empty
     * where neither has any named or numbered lines.
     */
    fun layers(roads: MvtLayer?, language: String, water: MvtLayer? = null): List<MvtLayer> {
        val extent = roads?.extent ?: water?.extent ?: return emptyList()
        val labels = ArrayList<MvtFeature>()
        val numbers = ArrayList<MvtFeature>()
        roads?.let { collectRoadLabels(it, language, labels, numbers) }
        water?.let { collectWaterwayLabels(it, language, extent, labels) }
        return listOfNotNull(
            labels.takeIf { it.isNotEmpty() }?.let { MvtLayer(OUTPUT_LINE_LABELS, extent, it) },
            numbers.takeIf { it.isNotEmpty() }?.let { MvtLayer(OUTPUT_ROAD_NUMBERS, extent, it) }
        )
    }

    private fun collectRoadLabels(
        roads: MvtLayer,
        language: String,
        labels: MutableList<MvtFeature>,
        numbers: MutableList<MvtFeature>
    ) {
        for (feature in roads.features) {
            if (feature.type != MvtGeometryType.LINE_STRING || feature.geometry.isEmpty()) continue
            val kind = feature.string(KEY_KIND)
            val detail = feature.string(KEY_DETAIL)
            val ref = feature.string(KEY_REF)
            OpenHikesLineLabelCategory.name(kind, detail)?.let { category ->
                val name = OpenHikesLabelTileComposer.name(feature, language)?.let(::oneLine)
                if (!name.isNullOrEmpty()) labels += lineLabel(name, category, feature.geometry)
            }
            OpenHikesLineLabelCategory.number(kind, detail)?.let { category ->
                firstRoadNumber(ref)?.let { number -> labels += lineLabel(number, category, feature.geometry) }
            }
            OpenHikesNumberedRoad.of(kind, detail)?.let { road ->
                val plate = roadNumbers(ref)
                if (plate.isNotEmpty()) {
                    numbers += roadNumber(plate.joinToString(separator = "\n"), road, feature.geometry)
                }
            }
        }
    }

    /**
     * The names along [water]'s rivers, canals and streams, their lines brought to the output's
     * [extent] where the archive wrote the water layer at another, so a name lies on its river.
     */
    private fun collectWaterwayLabels(water: MvtLayer, language: String, extent: Int, labels: MutableList<MvtFeature>) {
        water.features.forEach { feature ->
            if (feature.type == MvtGeometryType.LINE_STRING && feature.geometry.isNotEmpty()) {
                val category = OpenHikesLineLabelCategory.waterway(
                    kind = feature.string(KEY_KIND),
                    detail = feature.string(KEY_DETAIL)
                )
                val name = category?.let { OpenHikesLabelTileComposer.name(feature, language)?.let(::oneLine) }
                val geometry = if (category != null && !name.isNullOrEmpty()) {
                    rescaledLines(feature.geometry, from = water.extent, to = extent)
                } else {
                    IntArray(0)
                }
                if (category != null && !name.isNullOrEmpty() && geometry.isNotEmpty()) {
                    labels += lineLabel(name, category, geometry)
                }
            }
        }
    }

    private fun rescaledLines(geometry: IntArray, from: Int, to: Int): IntArray = if (from == to) {
        geometry
    } else {
        MvtGeometryCodec.encodeLines(
            MvtGeometryCodec.decodeLines(geometry).map { line ->
                line.map { MvtPoint(rescaled(it.x, from, to), rescaled(it.y, from, to)) }
            }
        )
    }

    private fun rescaled(value: Int, from: Int, to: Int): Int = Math.round(value.toDouble() * to / from).toInt()

    private fun lineLabel(text: String, category: OpenHikesLineLabelCategory, geometry: IntArray) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf(
            PROP_LABEL to MvtValue.Text(text),
            PROP_CATEGORY to MvtValue.Text(category.key),
            PROP_MIN_ZOOM to MvtValue.IntNum(category.firstZoom.toLong()),
            PROP_SORT to MvtValue.IntNum(category.ordinal.toLong())
        ),
        geometry = geometry
    )

    private fun roadNumber(text: String, road: OpenHikesNumberedRoad, geometry: IntArray) = MvtFeature(
        type = MvtGeometryType.LINE_STRING,
        properties = mapOf(
            PROP_LABEL to MvtValue.Text(text),
            PROP_ROAD to MvtValue.Text(road.key),
            PROP_MIN_ZOOM to MvtValue.IntNum(road.firstZoom.toLong()),
            PROP_SORT to MvtValue.IntNum(road.ordinal.toLong())
        ),
        geometry = geometry
    )
}
