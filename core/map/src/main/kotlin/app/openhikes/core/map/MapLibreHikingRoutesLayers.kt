package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.value.IconPitchAlignment
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.expressions.value.SymbolPlacement
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MissingImageRequest
import org.maplibre.compose.map.MissingImageResolver
import org.maplibre.compose.map.ResolvedStyleImage
import org.maplibre.compose.sources.CustomGeometrySource
import org.maplibre.compose.sources.CustomGeometrySourceOptions
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.sources.rememberCustomGeometrySource
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.util.MaplibreComposable

/**
 * The hiking-routes layer: OpenStreetMap's `route=hiking` relations drawn from OpenHikes's own route
 * squares as MapLibre line and symbol layers, in Waymarked Trails' look ([HikingRoutesRenderPlan]),
 * over whichever map is chosen and under every line the app draws.
 */
@Composable
@MaplibreComposable
internal fun HikingRoutesLayers(provider: HikingRoutesTileProvider) {
    val source = rememberCustomGeometrySource(
        options = CustomGeometrySourceOptions {
            minZoom = HikingRoutesRenderPlan.minimumCameraZoom
            maxZoom = SOURCE_MAX_ZOOM
            buffer = HikingRoutesTileFeatures.REACH_DP
            tolerance = SOURCE_TOLERANCE
            clip = true
        },
        provider = provider
    )
    HikingRoutesInvalidationEffect(source = source, provider = provider)
    for (layer in HikingRoutesRenderPlan.strokeLayers) {
        LineLayer(
            id = layer.id,
            source = source,
            minZoom = layer.minZoom,
            maxZoom = layer.maxZoom,
            filter = switch(
                input = feature[HikingRoutesRenderPlan.NETWORKS_PROPERTY],
                case(label = layer.networkMasks, output = const(true)),
                fallback = const(false)
            ),
            color = const(Color(layer.color)),
            width = const(layer.widthDp.dp),
            dasharray = layer.dashInWidths?.let { const(it) },
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }
    for (layer in HikingRoutesRenderPlan.signLayers) {
        val padding = layer.paddingDp.dp
        SymbolLayer(
            id = layer.id,
            source = source,
            minZoom = layer.minZoom,
            maxZoom = layer.maxZoom,
            filter = feature.has(layer.signsProperty),
            placement = const(SymbolPlacement.Line),
            spacing = const(layer.spacingDp.dp),
            iconImage = image(feature[layer.signsProperty].asString()),
            iconPadding = const(DpPadding(left = padding, top = padding, right = padding, bottom = padding)),
            iconRotationAlignment = const(IconRotationAlignment.Viewport),
            iconPitchAlignment = const(IconPitchAlignment.Viewport)
        )
    }
}

/**
 * Hands MapLibre every hiking-routes sign row it finds missing, drawn at the screen's density off
 * the main thread. Installed once a map exists, before any tile of the layer can be drawn.
 */
@Composable
internal fun HikingRouteSignImagesEffect(mapState: MapState, defaultDispatcher: CoroutineDispatcher) {
    val density = LocalDensity.current.density
    val resolver = remember(density, defaultDispatcher) {
        val renderer = HikingRouteSignRenderer(density)
        object : MissingImageResolver {
            override suspend fun resolve(request: MissingImageRequest): ResolvedStyleImage? {
                val row = HikingRouteSignRow.fromImageId(request.id) ?: return null
                return withContext(defaultDispatcher) {
                    ResolvedStyleImage.fromBitmap(renderer.render(row).asImageBitmap())
                }
            }
        }
    }
    SideEffect { mapState.missingImageResolver = resolver }
}

@Composable
private fun HikingRoutesInvalidationEffect(source: CustomGeometrySource, provider: HikingRoutesTileProvider) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, source, provider) {
        val activeMap = mapState ?: return@LaunchedEffect
        provider.collectInvalidations { tile ->
            activeMap.style.sources[source]?.invalidateTile(TileCoordinate(tile.z, tile.x.toLong(), tile.y.toLong()))
        }
    }
}

private const val SOURCE_MAX_ZOOM = 16
private const val SOURCE_TOLERANCE = 0.375f
