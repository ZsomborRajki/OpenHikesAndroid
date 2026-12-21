package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.any
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.neq
import org.maplibre.compose.expressions.dsl.step
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.MaplibreComposable

private const val ROADS_LAYER = "roads"

private val TRUNK_DETAILS = listOf("trunk", "trunk_link")
private val PRIMARY_DETAILS = listOf("primary", "primary_link")
private val SECONDARY_DETAILS = listOf("secondary", "secondary_link")
private val MAJOR_NON_TERTIARY_DETAILS = TRUNK_DETAILS + PRIMARY_DETAILS + SECONDARY_DETAILS
private val MOTORWAY_KINDS = listOf("highway", "motorway", "motorway_link")

/**
 * The basemap's roads, railways, ferries, aeroways, and aerialways, drawn off bridges
 * ([onBridges] `false`, in [OpenHikesVectorLayerSlot.BUILT] under paths) or on bridges
 * ([onBridges] `true`, in [OpenHikesVectorLayerSlot.PATHS] over paths).
 *
 * All road casings are drawn before road fills so adjacent roads merge cleanly at junctions without
 * casing lines cutting across intersections; fills follow [OpenHikesRoadClass.entries] z-order.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesBasemapRoadLayers(source: VectorSource, palette: OpenHikesVectorPalette, onBridges: Boolean) {
    val bridgeFilter = feature["is_bridge"].asBoolean(const(false)) eq const(onBridges)
    val idPrefix = if (onBridges) "openhikes-road-bridges" else "openhikes-roads"

    if (!onBridges) {
        OpenHikesFerryLayer(source = source, palette = palette)
    }

    for (roadClass in OpenHikesRoadClass.entries) {
        val filter = all(roadClassFilter(roadClass), bridgeFilter)
        LineLayer(
            id = "$idPrefix-${roadClass.key}-casing",
            source = source,
            sourceLayer = ROADS_LAYER,
            minZoom = maxOf(OpenHikesRoadStyle.SURFACED_ROAD_ZOOM, roadClass.minZoom).toFloat(),
            filter = filter,
            color = const(roadClass.casingColor(palette)),
            width = roadZoomWidth(OpenHikesRoadStyle.casingStops(roadClass)),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }

    for (roadClass in OpenHikesRoadClass.entries) {
        val filter = all(roadClassFilter(roadClass), bridgeFilter)
        val fillColor = if (roadClass.usesFarGray) {
            step(
                input = zoom(),
                fallback = const(palette.unimportantRoad),
                OpenHikesRoadStyle.SURFACED_ROAD_ZOOM to const(roadClass.fillColor(palette))
            )
        } else {
            const(roadClass.fillColor(palette))
        }
        LineLayer(
            id = "$idPrefix-${roadClass.key}",
            source = source,
            sourceLayer = ROADS_LAYER,
            minZoom = roadClass.minZoom.toFloat(),
            filter = filter,
            color = fillColor,
            width = roadZoomWidth(roadClass.widthStops),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }

    if (!onBridges) {
        OpenHikesAerowayLayers(source = source, palette = palette)
    }
    OpenHikesRailwayLayers(source = source, palette = palette, bridgeFilter = bridgeFilter, idPrefix = idPrefix)
    if (!onBridges) {
        OpenHikesAerialwayLayers(source = source, palette = palette, idPrefix = "openhikes-aerialway")
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesFerryLayer(source: VectorSource, palette: OpenHikesVectorPalette) {
    LineLayer(
        id = "openhikes-ferries",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.FERRY_WIDTHS.first().first.toFloat(),
        filter = feature["kind"].asString(const("")) eq const("ferry"),
        color = const(palette.ferry),
        width = roadZoomWidth(OpenHikesRoadStyle.FERRY_WIDTHS),
        dasharray = const(OpenHikesRoadStyle.FERRY_DASH),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesAerowayLayers(source: VectorSource, palette: OpenHikesVectorPalette) {
    LineLayer(
        id = "openhikes-aeroway-taxiway",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.TAXIWAY_WIDTHS.first().first.toFloat(),
        filter = all(
            feature["kind"].asString(const("")) eq const("aeroway"),
            feature["kind_detail"].asString(const("")) eq const("taxiway")
        ),
        color = const(palette.aeroway),
        width = roadZoomWidth(OpenHikesRoadStyle.TAXIWAY_WIDTHS),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "openhikes-aeroway-runway",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RUNWAY_WIDTHS.first().first.toFloat(),
        filter = all(
            feature["kind"].asString(const("")) eq const("aeroway"),
            feature["kind_detail"].asString(const("")) eq const("runway")
        ),
        color = const(palette.aeroway),
        width = roadZoomWidth(OpenHikesRoadStyle.RUNWAY_WIDTHS),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesRailwayLayers(
    source: VectorSource,
    palette: OpenHikesVectorPalette,
    bridgeFilter: Expression<BooleanValue>,
    idPrefix: String
) {
    val isRail = all(feature["kind"].asString(const("")) eq const("rail"), bridgeFilter)
    val detail = feature["kind_detail"].asString(const(""))

    OpenHikesMinorRailwayLayers(
        source = source,
        palette = palette,
        isRail = isRail,
        detail = detail,
        idPrefix = idPrefix
    )
    LineLayer(
        id = "$idPrefix-rail-light",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_LIGHT_WIDTHS.first().first.toFloat(),
        filter = all(
            isRail,
            switch(
                input = detail,
                case(label = OpenHikesRoadStyle.RAILWAY_NOT_LIGHT_DETAILS, output = const(false)),
                fallback = const(true)
            )
        ),
        color = const(palette.railwayMinor),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_LIGHT_WIDTHS),
        join = const(LineJoin.Round)
    )
    val mainRailFilter = all(
        isRail,
        switch(
            input = detail,
            case(label = OpenHikesRoadStyle.RAILWAY_MAIN_DETAILS, output = const(true)),
            fallback = const(false)
        )
    )
    LineLayer(
        id = "$idPrefix-rail-main",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_MAIN_WIDTHS.first().first.toFloat(),
        filter = mainRailFilter,
        color = const(palette.railway),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_MAIN_WIDTHS),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "$idPrefix-rail-main-dash",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_DASH_WIDTHS.first().first.toFloat(),
        filter = mainRailFilter,
        color = const(palette.railwayDash),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_DASH_WIDTHS),
        dasharray = const(OpenHikesRoadStyle.RAILWAY_DASH_PATTERN),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesMinorRailwayLayers(
    source: VectorSource,
    palette: OpenHikesVectorPalette,
    isRail: Expression<BooleanValue>,
    detail: Expression<org.maplibre.compose.expressions.value.StringValue>,
    idPrefix: String
) {
    LineLayer(
        id = "$idPrefix-rail-subway",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_SUBWAY_WIDTHS.first().first.toFloat(),
        filter = all(isRail, detail eq const(OpenHikesRoadStyle.RAILWAY_SUBWAY_DETAIL)),
        color = const(palette.railwayMuted),
        opacity = const(OpenHikesRoadStyle.RAILWAY_SUBWAY_OPACITY),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_SUBWAY_WIDTHS),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "$idPrefix-rail-disused",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_DISUSED_MIN_ZOOM.toFloat(),
        filter = all(isRail, detail eq const(OpenHikesRoadStyle.RAILWAY_DISUSED_DETAIL)),
        color = const(palette.railwayMuted),
        width = const(OpenHikesRoadStyle.RAILWAY_DISUSED_WIDTH_DP.dp),
        dasharray = const(OpenHikesRoadStyle.RAILWAY_DISUSED_DASH),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "$idPrefix-rail-miniature",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_MINIATURE_WIDTHS.first().first.toFloat(),
        filter = all(isRail, detail eq const(OpenHikesRoadStyle.RAILWAY_MINIATURE_DETAIL)),
        color = const(palette.railwayMuted),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_MINIATURE_WIDTHS),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "$idPrefix-rail-tram",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.RAILWAY_TRAM_WIDTHS.first().first.toFloat(),
        filter = all(isRail, detail eq const(OpenHikesRoadStyle.RAILWAY_TRAM_DETAIL)),
        color = const(palette.railwayMinor),
        width = roadZoomWidth(OpenHikesRoadStyle.RAILWAY_TRAM_WIDTHS),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
internal fun OpenHikesAerialwayLayers(source: VectorSource, palette: OpenHikesVectorPalette, idPrefix: String) {
    val filter = feature["kind"].asString(const("")) eq const("aerialway")
    LineLayer(
        id = "$idPrefix-cable",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.AERIALWAY_MIN_ZOOM.toFloat(),
        filter = filter,
        color = const(palette.aerialway),
        width = const(OpenHikesRoadStyle.AERIALWAY_CABLE_WIDTH_DP.dp),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "$idPrefix-ticks",
        source = source,
        sourceLayer = ROADS_LAYER,
        minZoom = OpenHikesRoadStyle.AERIALWAY_MIN_ZOOM.toFloat(),
        filter = filter,
        color = const(palette.aerialwayTick),
        width = const(OpenHikesRoadStyle.AERIALWAY_TICK_WIDTH_DP.dp),
        dasharray = const(OpenHikesRoadStyle.AERIALWAY_TICK_DASH),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
}

private fun roadClassFilter(roadClass: OpenHikesRoadClass): Expression<BooleanValue> {
    val kind = feature["kind"].asString(const(""))
    val detail = feature["kind_detail"].asString(const(""))
    return when (roadClass) {
        OpenHikesRoadClass.SERVICE -> any(
            all(kind eq const("minor_road"), detail eq const("service")),
            // The archive's other ways, never sorted into a class, stay drawn as the plainest road.
            all(kind eq const("other"), detail neq const("living_street"))
        )
        OpenHikesRoadClass.PEDESTRIAN -> all(
            kind eq const("path"),
            switch(
                input = detail,
                case(label = OpenHikesRoadStyle.PEDESTRIAN_PATH_DETAILS, output = const(true)),
                fallback = const(false)
            )
        )
        OpenHikesRoadClass.LIVING_STREET -> all(kind eq const("other"), detail eq const("living_street"))
        OpenHikesRoadClass.MINOR -> all(kind eq const("minor_road"), detail neq const("service"))
        OpenHikesRoadClass.TERTIARY -> all(
            kind eq const("major_road"),
            switch(
                input = detail,
                case(label = MAJOR_NON_TERTIARY_DETAILS, output = const(false)),
                fallback = const(true)
            )
        )
        OpenHikesRoadClass.SECONDARY -> majorRoadDetailFilter(kind, detail, SECONDARY_DETAILS)
        OpenHikesRoadClass.PRIMARY -> majorRoadDetailFilter(kind, detail, PRIMARY_DETAILS)
        OpenHikesRoadClass.TRUNK -> majorRoadDetailFilter(kind, detail, TRUNK_DETAILS)
        OpenHikesRoadClass.MOTORWAY -> switch(
            input = kind,
            case(label = MOTORWAY_KINDS, output = const(true)),
            fallback = const(false)
        )
    }
}

private fun majorRoadDetailFilter(
    kind: Expression<org.maplibre.compose.expressions.value.StringValue>,
    detail: Expression<org.maplibre.compose.expressions.value.StringValue>,
    details: List<String>
): Expression<BooleanValue> = any(
    switch(input = kind, case(label = details, output = const(true)), fallback = const(false)),
    all(
        kind eq const("major_road"),
        switch(input = detail, case(label = details, output = const(true)), fallback = const(false))
    )
)

@Suppress("SpreadOperator")
private fun roadZoomWidth(stops: List<Pair<Int, Float>>): Expression<NumberValue<Dp>> = interpolate(
    type = linear(),
    input = zoom(),
    *stops.map { (z, width) -> z to const(width.dp) }.toTypedArray()
)
