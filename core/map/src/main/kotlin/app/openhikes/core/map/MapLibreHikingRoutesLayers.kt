package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.IconPitchAlignment
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.CustomGeometrySource
import org.maplibre.compose.sources.CustomGeometrySourceOptions
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.rememberCustomGeometrySource
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.MaplibreComposable

/**
 * The hiking-routes layer: OpenStreetMap's `route=hiking` relations drawn from OpenHikes's own route
 * squares as MapLibre line and symbol layers, in Waymarked Trails' look ([HikingRoutesRenderPlan]),
 * over whichever map is chosen and under every line the app draws. [lines] are the line layers for
 * the map drawn ([hikingRoutesLines]): over a dark one, on a light casing.
 */
@Composable
@MaplibreComposable
internal fun HikingRoutesLayers(
    provider: HikingRoutesTileProvider,
    lines: HikingRoutesLinePlan,
    details: MapDetailLoading? = null,
    retries: LiveMapTileRetries? = null
) {
    val source = rememberCustomGeometrySource(
        options = CustomGeometrySourceOptions {
            minZoom = HikingRoutesRenderPlan.minimumCameraZoom
            maxZoom = SOURCE_MAX_ZOOM
            buffer = HikingRoutesTileFeatures.REACH_DP
            tolerance = HikingRoutesTileFeatures.TOLERANCE_DP
            clip = true
        },
        provider = remember(provider, details) { details?.schedule(provider) ?: provider }
    )
    if (retries != null) HikingRoutesInvalidationEffect(source, provider, retries)
    // Every casing comes before every stroke, so each band's casing lies under all its lines. Keyed
    // by id, so switching between a light and a dark map only adds and takes away layers.
    for (casing in lines.casings) key(casing.id) { CasingLineLayer(casing = casing, source = source) }
    for (stroke in lines.strokes) key(stroke.id) { StrokeLineLayer(stroke = stroke, source = source) }
    HikingRouteSignLayers(source)
}

@Composable
@MaplibreComposable
internal fun HikingRouteSignLayers(source: CustomGeometrySource) {
    for (layer in HikingRoutesRenderPlan.signLayers) {
        val padding = layer.paddingDp.dp
        SymbolLayer(
            id = layer.id,
            source = source,
            minZoom = layer.minZoom,
            maxZoom = layer.maxZoom,
            filter = feature.has(HikingRoutesRenderPlan.SIGN_PROPERTY),
            placement = const(SymbolPlacement.Point),
            iconImage = image(feature[HikingRoutesRenderPlan.SIGN_PROPERTY].asString()),
            iconPadding = const(DpPadding(left = padding, top = padding, right = padding, bottom = padding)),
            iconRotationAlignment = const(IconRotationAlignment.Viewport),
            iconPitchAlignment = const(IconPitchAlignment.Viewport)
        )
    }
}

@Composable
@MaplibreComposable
private fun CasingLineLayer(casing: HikingRouteCasingLayer, source: CustomGeometrySource) {
    LineLayer(
        id = casing.id,
        source = source,
        minZoom = casing.minZoom,
        maxZoom = casing.maxZoom,
        filter = networksAmong(casing.widthDpByMask.keys.sorted()),
        color = const(Color(casing.color)),
        // MapLibre reads a line's width from its networks once, as it lays out the tile.
        width = switch(
            input = feature[HikingRoutesRenderPlan.NETWORKS_PROPERTY],
            cases = casing.masksByWidthDp.map { (widthDp, masks) -> case(label = masks, output = const(widthDp.dp)) },
            fallback = const(0.dp)
        ),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun StrokeLineLayer(stroke: HikingRouteStrokeLayer, source: CustomGeometrySource) {
    LineLayer(
        id = stroke.id,
        source = source,
        minZoom = stroke.minZoom,
        maxZoom = stroke.maxZoom,
        filter = networksAmong(stroke.networkMasks),
        color = const(Color(stroke.color)),
        width = const(stroke.widthDp.dp),
        dasharray = stroke.dashInWidths?.let { const(it) },
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

/** Whether a line's `networks` property is one of [masks]. */
private fun networksAmong(masks: List<Int>): Expression<BooleanValue> = switch(
    input = feature[HikingRoutesRenderPlan.NETWORKS_PROPERTY],
    case(label = masks, output = const(true)),
    fallback = const(false)
)

/**
 * The hiking-routes line layers for this map as it is drawn now: cased over a dark map, Waymarked
 * Trails' own over a light one, whichever theme the phone uses (see [HikingRoutesRenderPlan]).
 */
@Composable
@ReadOnlyComposable
internal fun MapBackdrop.hikingRoutesLines(): HikingRoutesLinePlan = HikingRoutesRenderPlan.linesOver(isDrawnDark())

/**
 * Hands MapLibre every hiking-routes sign it finds missing, drawn at the screen's density off
 * the main thread. Installed once a map exists, before any tile of the layer can be drawn.
 */
@Composable
internal fun HikingRouteSignImagesEffect(mapState: MapState, provider: HikingRoutesTileProvider) {
    val density = LocalDensity.current.density
    val resolver = remember(density, provider) { provider.signImageResolver(density) }
    SideEffect { mapState.missingImageResolver = resolver }
}

@Composable
private fun HikingRoutesInvalidationEffect(
    source: CustomGeometrySource,
    provider: HikingRoutesTileProvider,
    retries: LiveMapTileRetries
) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, source, provider, retries) {
        val activeMap = mapState ?: return@LaunchedEffect
        provider.collectInvalidations(retries) { tile ->
            activeMap.style.sources[source]?.invalidateTile(TileCoordinate(tile.z, tile.x.toLong(), tile.y.toLong()))
        }
    }
}

private const val SOURCE_MAX_ZOOM = 16
