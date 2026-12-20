package app.openhikes.core.map

import androidx.compose.ui.graphics.Color

/**
 * How the OpenHikes map draws each class of road, railway, ferry, aeroway, and aerialway by zoom,
 * after OpenStreetMap Carto (`roads.mss`, `aerialways.mss`) and iOS's `VectorTileRoadStyle`.
 *
 * Road classes are ordered from bottom to top ([OpenHikesRoadClass.entries]) matching Carto's
 * `z_order` so higher-classification road surfaces run continuously across junctions. Casings start
 * at [SURFACED_ROAD_ZOOM] (z12), where a road becomes wide enough for a border on each side.
 */
internal object OpenHikesRoadStyle {
    const val SURFACED_ROAD_ZOOM = 12

    /** Casing width on each side of a surfaced road, in dp, from [SURFACED_ROAD_ZOOM]. */
    val CASING_SIDE_STOPS: List<Pair<Int, Float>> = listOf(12 to 0.5f, 14 to 0.75f, 16 to 1.0f, 20 to 2.0f)

    /**
     * The basemap's `path` details drawn as streets rather than paths: a pedestrian street and a
     * pier's deck. The path layers leave them to the roads (`OpenHikesPathTileComposer.BASEMAP_NOT_PATHS`).
     */
    val PEDESTRIAN_PATH_DETAILS: List<String> = listOf("pedestrian", "pier")

    /**
     * Main railway line (`rail`, `preserved`, or a railway the archive gives no detail):
     * solid bed + dashed sleeper center from z12.
     */
    val RAILWAY_MAIN_DETAILS: List<String> = listOf("rail", "preserved", "")
    val RAILWAY_MAIN_WIDTHS: List<Pair<Int, Float>> = listOf(
        10 to 0.5f,
        11 to 1.0f,
        12 to 2.0f,
        13 to 3.0f,
        17 to 3.0f,
        18 to 4.0f
    )
    val RAILWAY_DASH_WIDTHS: List<Pair<Int, Float>> = listOf(12 to 0.75f, 13 to 1.0f, 17 to 1.0f, 18 to 2.0f)
    val RAILWAY_DASH_PATTERN: List<Number> = listOf(8.0, 8.0)

    /** Light rail, narrow gauge, funicular, and monorail tracks. */
    val RAILWAY_LIGHT_DETAILS: List<String> = listOf("light_rail", "narrow_gauge", "funicular", "monorail")
    val RAILWAY_LIGHT_WIDTHS: List<Pair<Int, Float>> = listOf(10 to 0.75f, 12 to 1.0f, 13 to 2.0f)

    /** Tram tracks. */
    const val RAILWAY_TRAM_DETAIL = "tram"
    val RAILWAY_TRAM_WIDTHS: List<Pair<Int, Float>> = listOf(12 to 0.75f, 14 to 1.0f, 17 to 2.0f)

    /** Subway tracks (translucent). */
    const val RAILWAY_SUBWAY_DETAIL = "subway"
    const val RAILWAY_SUBWAY_OPACITY = 0.5f
    val RAILWAY_SUBWAY_WIDTHS: List<Pair<Int, Float>> = listOf(12 to 0.5f, 16 to 1.0f)

    /** Disused railway (pale dashed from z15). */
    const val RAILWAY_DISUSED_DETAIL = "disused"
    const val RAILWAY_DISUSED_MIN_ZOOM = 15
    const val RAILWAY_DISUSED_WIDTH_DP = 2.0f
    val RAILWAY_DISUSED_DASH: List<Number> = listOf(1.0, 2.0)

    /** Miniature railway (thin pale line from z15). */
    const val RAILWAY_MINIATURE_DETAIL = "miniature"
    val RAILWAY_MINIATURE_WIDTHS: List<Pair<Int, Float>> = listOf(15 to 1.0f, 17 to 2.0f)

    /**
     * The details drawn by a look other than the light one. A railway of any other detail, one
     * the archive adds later among them, is drawn light rather than not at all.
     */
    val RAILWAY_NOT_LIGHT_DETAILS: List<String> = RAILWAY_MAIN_DETAILS +
        listOf(RAILWAY_TRAM_DETAIL, RAILWAY_SUBWAY_DETAIL, RAILWAY_DISUSED_DETAIL, RAILWAY_MINIATURE_DETAIL)

    /** Ferry routes. */
    val FERRY_WIDTHS: List<Pair<Int, Float>> = listOf(8 to 0.5f, 12 to 1.0f, 16 to 2.0f)
    val FERRY_DASH: List<Number> = listOf(6.0, 4.0)

    /** Aeroways (runways and taxiways). */
    val RUNWAY_WIDTHS: List<Pair<Int, Float>> = listOf(
        11 to 2.0f,
        12 to 4.0f,
        13 to 6.0f,
        14 to 12.0f,
        15 to 18.0f,
        16 to 24.0f
    )
    val TAXIWAY_WIDTHS: List<Pair<Int, Float>> = listOf(
        11 to 1.0f,
        12 to 1.0f,
        13 to 2.0f,
        14 to 4.0f,
        15 to 6.0f,
        16 to 8.0f
    )

    /** Aerialways / mountain lifts: thin cable line + periodic cabin/chair ticks from z12. */
    const val AERIALWAY_MIN_ZOOM = 12
    const val AERIALWAY_CABLE_WIDTH_DP = 1.0f
    const val AERIALWAY_TICK_WIDTH_DP = 3.5f
    val AERIALWAY_TICK_DASH: List<Number> = listOf(0.4, 7.5)

    val SERVICE_WIDTHS: List<Pair<Int, Float>> = listOf(14 to 1.0f, 16 to 3.0f, 20 to 12.0f)
    val PEDESTRIAN_WIDTHS: List<Pair<Int, Float>> = listOf(13 to 1.0f, 14 to 2.0f, 16 to 6.0f, 20 to 24.0f)
    val LIVING_STREET_WIDTHS: List<Pair<Int, Float>> = listOf(
        12 to 0.5f,
        13 to 1.0f,
        14 to 2.0f,
        16 to 6.0f,
        20 to 24.0f
    )
    val MINOR_WIDTHS: List<Pair<Int, Float>> = listOf(12 to 0.5f, 13 to 1.0f, 14 to 2.0f, 16 to 6.0f, 20 to 24.0f)
    val TERTIARY_WIDTHS: List<Pair<Int, Float>> = listOf(10 to 0.5f, 12 to 1.0f, 14 to 4.0f, 16 to 7.0f, 20 to 25.0f)
    val SECONDARY_WIDTHS: List<Pair<Int, Float>> = listOf(
        9 to 0.5f,
        11 to 1.0f,
        12 to 2.0f,
        14 to 4.0f,
        16 to 8.0f,
        20 to 32.0f
    )
    val PRIMARY_WIDTHS: List<Pair<Int, Float>> = listOf(
        8 to 0.5f,
        10 to 1.0f,
        12 to 2.0f,
        14 to 5.0f,
        16 to 9.0f,
        20 to 36.0f
    )
    val TRUNK_WIDTHS: List<Pair<Int, Float>> = listOf(
        6 to 0.5f,
        9 to 1.0f,
        11 to 2.0f,
        12 to 3.0f,
        14 to 5.0f,
        16 to 10.0f,
        20 to 40.0f
    )
    val MOTORWAY_WIDTHS: List<Pair<Int, Float>> = listOf(
        5 to 0.5f,
        8 to 1.0f,
        10 to 2.0f,
        12 to 3.0f,
        14 to 6.0f,
        16 to 12.0f,
        20 to 48.0f
    )

    /**
     * Evaluates a piecewise-linear zoom curve at [zoom], clamping to the endpoints.
     */
    fun widthAt(stops: List<Pair<Int, Float>>, zoom: Float): Float {
        require(stops.isNotEmpty()) { "Zoom curve must have at least one stop" }
        return when {
            zoom <= stops.first().first -> stops.first().second
            zoom >= stops.last().first -> stops.last().second
            else -> {
                val upperIndex = stops.indexOfFirst { it.first >= zoom }.coerceAtLeast(1)
                val (z0, w0) = stops[upperIndex - 1]
                val (z1, w1) = stops[upperIndex]
                val t = (zoom - z0) / (z1 - z0).toFloat()
                w0 + (w1 - w0) * t
            }
        }
    }

    /**
     * Total casing width (`fillWidth + 2 * casingSideWidth`) at each surfaced zoom stop for [road].
     */
    fun casingStops(road: OpenHikesRoadClass): List<Pair<Int, Float>> {
        val minCasingZoom = maxOf(SURFACED_ROAD_ZOOM, road.minZoom)
        val zooms = (road.widthStops.map { it.first } + CASING_SIDE_STOPS.map { it.first })
            .filter { it >= minCasingZoom }
            .distinct()
            .sorted()
        return zooms.map { z ->
            z to (widthAt(road.widthStops, z.toFloat()) + 2f * widthAt(CASING_SIDE_STOPS, z.toFloat()))
        }
    }
}

/**
 * Road hierarchy ordered bottom-to-top by Carto `z_order`.
 */
internal enum class OpenHikesRoadClass(
    val key: String,
    val widthStops: List<Pair<Int, Float>>,
    val usesFarGray: Boolean = false
) {
    SERVICE(key = "service", widthStops = OpenHikesRoadStyle.SERVICE_WIDTHS),
    PEDESTRIAN(key = "pedestrian", widthStops = OpenHikesRoadStyle.PEDESTRIAN_WIDTHS),
    LIVING_STREET(key = "living-street", widthStops = OpenHikesRoadStyle.LIVING_STREET_WIDTHS),
    MINOR(key = "minor", widthStops = OpenHikesRoadStyle.MINOR_WIDTHS),
    TERTIARY(key = "tertiary", widthStops = OpenHikesRoadStyle.TERTIARY_WIDTHS, usesFarGray = true),
    SECONDARY(key = "secondary", widthStops = OpenHikesRoadStyle.SECONDARY_WIDTHS, usesFarGray = true),
    PRIMARY(key = "primary", widthStops = OpenHikesRoadStyle.PRIMARY_WIDTHS),
    TRUNK(key = "trunk", widthStops = OpenHikesRoadStyle.TRUNK_WIDTHS),
    MOTORWAY(key = "motorway", widthStops = OpenHikesRoadStyle.MOTORWAY_WIDTHS);

    val minZoom: Int get() = widthStops.first().first

    fun fillColor(palette: OpenHikesVectorPalette): Color = when (this) {
        SERVICE, MINOR, TERTIARY -> palette.roadSurface
        LIVING_STREET -> palette.livingStreet
        PEDESTRIAN -> palette.pedestrianRoad
        SECONDARY -> palette.secondaryRoad
        PRIMARY -> palette.primaryRoad
        TRUNK -> palette.trunkRoad
        MOTORWAY -> palette.motorway
    }

    fun casingColor(palette: OpenHikesVectorPalette): Color = when (this) {
        SERVICE, MINOR, LIVING_STREET -> palette.roadCasing
        PEDESTRIAN -> palette.pedestrianCasing
        TERTIARY -> palette.tertiaryCasing
        SECONDARY -> palette.secondaryCasing
        PRIMARY -> palette.primaryCasing
        TRUNK -> palette.trunkCasing
        MOTORWAY -> palette.motorwayCasing
    }
}
