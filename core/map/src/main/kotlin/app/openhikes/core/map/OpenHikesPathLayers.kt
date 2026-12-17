package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.vectortile.OpenHikesPathDash
import app.openhikes.core.common.vectortile.OpenHikesPathKind
import app.openhikes.core.common.vectortile.OpenHikesPathLevel
import app.openhikes.core.common.vectortile.OpenHikesPathTileComposer
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.any
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.condition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.gte
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.lte
import org.maplibre.compose.expressions.dsl.neq
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.NumberValue
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.CustomVectorTileSourceOptions
import org.maplibre.compose.sources.VectorTileProvider
import org.maplibre.compose.sources.rememberCustomVectorTileSource
import org.maplibre.compose.util.MaplibreComposable

/**
 * The OpenHikes map's composed source of paths and cliffs ([OpenHikesPathTileProvider]): the
 * extras' where a tile has them, the basemap's where it does not. One source serves both, so each
 * tile's extras are read and decoded once for its paths and its cliffs.
 */
@Composable
internal fun rememberOpenHikesPathSource(
    basemapProvider: VectorTileProvider,
    extrasProvider: VectorTileProvider,
    sourceSpec: OpenHikesVectorSourceSpec,
    pathTileProviderFactory: OpenHikesPathTileProviderFactory
): CustomVectorTileSource {
    val provider = remember(basemapProvider, extrasProvider, sourceSpec, pathTileProviderFactory) {
        pathTileProviderFactory.create(
            basemapProvider = basemapProvider,
            extrasProvider = extrasProvider,
            extrasMaxZoom = sourceSpec.extrasMaxZoom
        )
    }
    val source = rememberCustomVectorTileSource(
        options = CustomVectorTileSourceOptions {
            minZoom = OpenHikesPathStyle.PATHS_MIN_ZOOM
            maxZoom = sourceSpec.basemapMaxZoom
        },
        provider = provider
    )
    PathTileInvalidationEffect(source = source, provider = provider, maxZoom = sourceSpec.basemapMaxZoom)
    return source
}

/**
 * The OpenHikes map's paths, tracks and steps, from the composed [source]
 * ([rememberOpenHikesPathSource]). Drawn in [OpenHikesPathStyle]'s looks, crossings first:
 * tunnels' and bridges' edges, then the pale bands, then one layer per pattern.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesPathLayers(source: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    val drawn = feature[OpenHikesPathTileComposer.PROP_MIN_ZOOM].asNumber() lte zoom()
    val level = feature[OpenHikesPathTileComposer.PROP_LEVEL].asString()
    PathCrossingLayers(source = source, drawn = drawn, level = level, palette = palette)
    for (dash in OpenHikesPathDash.entries) {
        PathLineLayer(source = source, dash = dash, drawn = drawn, level = level, palette = palette)
    }
}

/**
 * The edges of tunnels and bridges, and the pale band under every path from
 * [OpenHikesPathStyle.BAND_ZOOM] (and under every crossing at once), drawn before any path.
 */
@Composable
@MaplibreComposable
private fun PathCrossingLayers(
    source: CustomVectorTileSource,
    drawn: Expression<BooleanValue>,
    level: Expression<StringValue>,
    palette: OpenHikesVectorPalette
) {
    LineLayer(
        id = "openhikes-paths-tunnel-casing",
        source = source,
        sourceLayer = OpenHikesPathTileComposer.OUTPUT_PATHS,
        minZoom = OpenHikesPathStyle.PATHS_MIN_ZOOM.toFloat(),
        filter = all(drawn, level eq const(OpenHikesPathLevel.TUNNEL.key)),
        color = const(palette.pathTunnelCasing),
        width = pathWidth(extraDp = OpenHikesPathStyle.BAND_PADDING_DP + OpenHikesPathStyle.CASING_PADDING_DP),
        dasharray = const(OpenHikesPathStyle.TUNNEL_CASING_DASH),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "openhikes-paths-bridge-casing",
        source = source,
        sourceLayer = OpenHikesPathTileComposer.OUTPUT_PATHS,
        minZoom = OpenHikesPathStyle.BRIDGE_CASING_ZOOM.toFloat(),
        filter = all(drawn, level eq const(OpenHikesPathLevel.BRIDGE.key)),
        color = const(palette.pathBridgeCasing),
        width = pathWidth(extraDp = OpenHikesPathStyle.BAND_PADDING_DP + OpenHikesPathStyle.CASING_PADDING_DP),
        cap = const(LineCap.Butt),
        join = const(LineJoin.Round)
    )
    LineLayer(
        id = "openhikes-paths-band",
        source = source,
        sourceLayer = OpenHikesPathTileComposer.OUTPUT_PATHS,
        minZoom = OpenHikesPathStyle.PATHS_MIN_ZOOM.toFloat(),
        filter = all(
            drawn,
            any(
                level neq const(OpenHikesPathLevel.GROUND.key),
                zoom() gte const(OpenHikesPathStyle.BAND_ZOOM.toFloat())
            )
        ),
        color = const(palette.pathBand),
        opacity = switch(
            input = level,
            case(label = OpenHikesPathLevel.GROUND.key, output = const(palette.pathBandOpacity)),
            fallback = const(1f)
        ),
        width = pathWidth(extraDp = OpenHikesPathStyle.BAND_PADDING_DP),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round)
    )
}

@Composable
@MaplibreComposable
private fun PathLineLayer(
    source: CustomVectorTileSource,
    dash: OpenHikesPathDash,
    drawn: Expression<BooleanValue>,
    level: Expression<StringValue>,
    palette: OpenHikesVectorPalette
) {
    val filter = all(drawn, feature[OpenHikesPathTileComposer.PROP_DASH].asString() eq const(dash.key))
    val color = pathColor(palette)
    val opacity = switch(
        input = level,
        case(label = OpenHikesPathLevel.TUNNEL.key, output = const(OpenHikesPathStyle.TUNNEL_OPACITY)),
        fallback = switch(
            input = feature[OpenHikesPathTileComposer.PROP_KIND].asString(),
            case(label = OpenHikesPathKind.TRACK.key, output = const(OpenHikesPathStyle.TRACK_OPACITY)),
            fallback = const(1f)
        )
    )
    val width = pathWidth(extraDp = 0f)
    val cap = const(OpenHikesPathStyle.cap(dash))
    val pattern = OpenHikesPathStyle.DASHES.getValue(dash)
    if (pattern.isEmpty()) {
        LineLayer(
            id = OpenHikesPathStyle.layerId(dash),
            source = source,
            sourceLayer = OpenHikesPathTileComposer.OUTPUT_PATHS,
            minZoom = OpenHikesPathStyle.PATHS_MIN_ZOOM.toFloat(),
            filter = filter,
            color = color,
            opacity = opacity,
            width = width,
            cap = cap,
            join = const(LineJoin.Round)
        )
    } else {
        LineLayer(
            id = OpenHikesPathStyle.layerId(dash),
            source = source,
            sourceLayer = OpenHikesPathTileComposer.OUTPUT_PATHS,
            minZoom = OpenHikesPathStyle.PATHS_MIN_ZOOM.toFloat(),
            filter = filter,
            color = color,
            opacity = opacity,
            width = width,
            dasharray = const(pattern),
            cap = cap,
            join = const(LineJoin.Round)
        )
    }
}

/** A path's color by its kind, faded where it is closed; steps take a footway's. */
private fun pathColor(palette: OpenHikesVectorPalette): Expression<ColorValue> {
    val kind = feature[OpenHikesPathTileComposer.PROP_KIND].asString()
    fun byKind(footway: Color, track: Color, cycleway: Color, bridleway: Color): Expression<ColorValue> = switch(
        input = kind,
        case(label = OpenHikesPathKind.TRACK.key, output = const(track)),
        case(label = OpenHikesPathKind.CYCLEWAY.key, output = const(cycleway)),
        case(label = OpenHikesPathKind.BRIDLEWAY.key, output = const(bridleway)),
        fallback = const(footway)
    )
    return switch(
        condition(
            test = feature[OpenHikesPathTileComposer.PROP_CLOSED].asBoolean(const(false)),
            output = byKind(
                footway = palette.footpathClosed,
                track = palette.trackClosed,
                cycleway = palette.cyclewayClosed,
                bridleway = palette.bridlewayClosed
            )
        ),
        fallback = byKind(palette.footpath, palette.track, palette.cycleway, palette.bridleway)
    )
}

/** A path's width by its kind at each of [OpenHikesPathStyle.WIDTH_ZOOMS], narrower where closed. */
private fun pathWidth(extraDp: Float): Expression<NumberValue<Dp>> {
    val kind = feature[OpenHikesPathTileComposer.PROP_KIND].asString()
    val closed = feature[OpenHikesPathTileComposer.PROP_CLOSED].asBoolean(const(false))
    fun width(widths: List<Float>, index: Int, scale: Float) = const((widths[index] * scale + extraDp).dp)
    fun at(index: Int, scale: Float): Expression<NumberValue<Dp>> = switch(
        input = kind,
        case(label = OpenHikesPathKind.TRACK.key, output = width(OpenHikesPathStyle.TRACK_WIDTHS, index, scale)),
        case(label = OpenHikesPathKind.STEPS.key, output = width(OpenHikesPathStyle.STEPS_WIDTHS, index, scale)),
        fallback = width(OpenHikesPathStyle.PATH_WIDTHS, index, scale)
    )
    fun stop(index: Int): Pair<Int, Expression<NumberValue<Dp>>> = OpenHikesPathStyle.WIDTH_ZOOMS[index] to switch(
        condition(test = closed, output = at(index, OpenHikesPathStyle.CLOSED_WIDTH_SCALE)),
        fallback = at(index, 1f)
    )
    val stops = OpenHikesPathStyle.WIDTH_ZOOMS.indices.map(::stop)
    return interpolate(linear(), zoom(), stops[0], stops[1], stops[2], stops.last())
}

@Composable
private fun PathTileInvalidationEffect(
    source: CustomVectorTileSource,
    provider: OpenHikesPathTileProvider,
    maxZoom: Int
) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, source, provider, maxZoom) {
        val activeMap = mapState ?: return@LaunchedEffect
        provider.collectInvalidations(
            isTileVisible = { tile ->
                val viewport = activeMap.viewport
                viewport == null ||
                    isComposedTileVisible(
                        tile = tile,
                        cameraZoom = viewport.cameraPosition.zoom,
                        visibleBounds = viewport.visibleBounds,
                        maxZoom = maxZoom
                    )
            },
            onInvalidate = { tile -> activeMap.style.sources[source]?.invalidateTile(tile) }
        )
    }
}
