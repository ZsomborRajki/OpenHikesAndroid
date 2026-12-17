package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.common.vectortile.OpenHikesWaterTileComposer
import kotlin.math.floor
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.all
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.case
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.not
import org.maplibre.compose.expressions.dsl.switch
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.sources.CustomVectorTileSource
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.compose.util.VisibleBounds
import org.maplibre.spatialk.geojson.BoundingBox

private const val MAX_MAPLIBRE_ZOOM = 24f

/**
 * Repeatable horizontal water-stripe pattern matching iOS `carto-pattern-intermittent_water.svg`
 * (`2dp` water band / `2dp` transparent gap on a `32dp` square tile).
 */
internal data class IntermittentWaterPatternPainter(private val waterColor: Color) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    override fun DrawScope.onDraw() {
        val rowHeight = size.height / STRIPE_ROWS
        val bandHeight = rowHeight * STRIPE_FILL_FRACTION
        for (row in 0 until STRIPE_ROWS) {
            drawRect(
                color = waterColor,
                topLeft = Offset(x = 0f, y = row * rowHeight),
                size = Size(width = size.width, height = bandHeight)
            )
        }
    }

    companion object {
        const val PATTERN_SIZE_DP = 32f
        private const val STRIPE_ROWS = 8
        private const val STRIPE_FILL_FRACTION = 0.5f
    }
}

/**
 * Draws waterway glows, open waterway strokes, intermittent dashed strokes, 3-pass culverts,
 * perennial water polygons, and patterned seasonal water polygons from [waterSource].
 *
 * Rendered above land ground and relief layers so narrow streams stay legible over forest and
 * shaded slopes, and below bridge areas, roads, footpaths, hike overlays, and POIs.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesWaterLayers(
    waterSource: CustomVectorTileSource,
    waterProvider: OpenHikesWaterTileProvider,
    maxZoom: Int,
    palette: OpenHikesVectorPalette
) {
    WaterTileInvalidationEffect(
        waterSource = waterSource,
        waterProvider = waterProvider,
        maxZoom = maxZoom
    )

    OpenHikesWaterwayGlowLayers(waterSource = waterSource, palette = palette)
    OpenHikesWaterwaySolidLayers(waterSource = waterSource, palette = palette)
    OpenHikesWaterwayIntermittentLayers(waterSource = waterSource, palette = palette)
    OpenHikesWaterwayCulvertLayers(waterSource = waterSource, palette = palette)

    FillLayer(
        id = "openhikes-water",
        source = waterSource,
        sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_AREAS,
        color = const(palette.water)
    )

    val intermittentPattern = remember(palette.water) {
        IntermittentWaterPatternPainter(waterColor = palette.water)
    }
    FillLayer(
        id = "openhikes-water-intermittent",
        source = waterSource,
        sourceLayer = OpenHikesWaterTileComposer.OUTPUT_INTERMITTENT_AREAS,
        pattern = image(
            value = intermittentPattern,
            size = DpSize(
                IntermittentWaterPatternPainter.PATTERN_SIZE_DP.dp,
                IntermittentWaterPatternPainter.PATTERN_SIZE_DP.dp
            )
        )
    )
}

@Composable
@MaplibreComposable
private fun OpenHikesWaterwayGlowLayers(waterSource: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    for (band in OpenHikesWaterRenderPlan.solidGlowBands) {
        LineLayer(
            id = band.id,
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = band.maxZoom ?: MAX_MAPLIBRE_ZOOM,
            filter = waterwayFilter(
                kinds = band.kinds,
                intermittent = false,
                includeCulverts = band.spec.includeCulverts
            ),
            color = const(palette.waterGlow.copy(alpha = band.spec.alpha)),
            width = const(band.spec.widthDp.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }
    for (band in OpenHikesWaterRenderPlan.intermittentGlowBands) {
        LineLayer(
            id = band.id,
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = band.maxZoom ?: MAX_MAPLIBRE_ZOOM,
            filter = waterwayFilter(
                kinds = band.kinds,
                intermittent = true,
                includeCulverts = false
            ),
            color = const(palette.waterGlow.copy(alpha = band.spec.alpha)),
            width = const(band.spec.widthDp.dp),
            dasharray = const(band.spec.dashArrayInWidths),
            cap = const(LineCap.Butt),
            join = const(LineJoin.Round)
        )
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesWaterwaySolidLayers(waterSource: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    for (band in OpenHikesWaterRenderPlan.solidBands) {
        val widthExpr = if (band.isTopOpenEnded) {
            const(band.spec.startWidthDp.dp)
        } else {
            interpolate(
                type = linear(),
                input = zoom(),
                band.zoom to const(band.spec.startWidthDp.dp),
                (band.zoom + 1) to const(band.spec.endWidthDp.dp)
            )
        }
        LineLayer(
            id = band.id,
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = band.maxZoom ?: MAX_MAPLIBRE_ZOOM,
            filter = waterwayFilter(
                kinds = band.kinds,
                intermittent = false,
                includeCulverts = band.spec.includeCulverts
            ),
            color = const(palette.water),
            width = widthExpr,
            cap = const(LineCap.Round),
            join = const(LineJoin.Round)
        )
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesWaterwayIntermittentLayers(waterSource: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    for (band in OpenHikesWaterRenderPlan.intermittentBands) {
        LineLayer(
            id = band.id,
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = band.maxZoom ?: MAX_MAPLIBRE_ZOOM,
            filter = waterwayFilter(
                kinds = band.kinds,
                intermittent = true,
                includeCulverts = false
            ),
            color = const(palette.water),
            width = const(band.spec.widthDp.dp),
            dasharray = const(band.spec.dashArrayInWidths),
            cap = const(LineCap.Butt),
            join = const(LineJoin.Round)
        )
    }
}

@Composable
@MaplibreComposable
private fun OpenHikesWaterwayCulvertLayers(waterSource: CustomVectorTileSource, palette: OpenHikesVectorPalette) {
    for (band in OpenHikesWaterRenderPlan.culvertBands) {
        val maxZoom = band.maxZoom ?: MAX_MAPLIBRE_ZOOM
        val filter = culvertFilter(band.kinds)
        LineLayer(
            id = "${band.id}-outer",
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = maxZoom,
            filter = filter,
            color = const(palette.waterTunnelFill),
            width = const(band.spec.outerWidthDp.dp),
            cap = const(LineCap.Butt),
            join = const(LineJoin.Round)
        )
        LineLayer(
            id = "${band.id}-dash",
            source = waterSource,
            sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
            minZoom = band.minZoom,
            maxZoom = maxZoom,
            filter = filter,
            color = const(palette.water),
            width = const(band.spec.outerWidthDp.dp),
            dasharray = const(band.spec.dashArrayInOuterWidths),
            cap = const(LineCap.Butt),
            join = const(LineJoin.Round)
        )
        if (band.spec.innerWidthDp > 0f) {
            LineLayer(
                id = "${band.id}-inner",
                source = waterSource,
                sourceLayer = OpenHikesWaterTileComposer.OUTPUT_WATER_LINES,
                minZoom = band.minZoom,
                maxZoom = maxZoom,
                filter = filter,
                color = const(palette.waterTunnelFill),
                width = const(band.spec.innerWidthDp.dp),
                cap = const(LineCap.Butt),
                join = const(LineJoin.Round)
            )
        }
    }
}

@Composable
private fun WaterTileInvalidationEffect(
    waterSource: CustomVectorTileSource,
    waterProvider: OpenHikesWaterTileProvider,
    maxZoom: Int
) {
    val mapState = LocalMapState.current
    LaunchedEffect(mapState, waterSource, waterProvider, maxZoom) {
        val activeMap = mapState ?: return@LaunchedEffect
        waterProvider.collectInvalidations(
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
            onInvalidate = { tile ->
                activeMap.style.sources[waterSource]?.invalidateTile(tile)
            }
        )
    }
}

internal fun isComposedTileVisible(
    tile: TileCoordinate,
    cameraZoom: Double,
    visibleBounds: VisibleBounds,
    maxZoom: Int
): Boolean {
    val activeZoom = floor(cameraZoom).toInt().coerceAtMost(maxZoom)
    return tile.zoomLevel == activeZoom &&
        OpenHikesReliefContourSpec.boundsIntersect(
            tileBounds = tile.bounds,
            viewportBounds = BoundingBox(
                southwest = visibleBounds.southwest,
                northeast = visibleBounds.northeast
            )
        )
}

private fun waterwayFilter(
    kinds: List<String>,
    intermittent: Boolean,
    includeCulverts: Boolean
): Expression<BooleanValue> {
    val kindMatches = switch(
        input = feature[OpenHikesWaterTileComposer.PROP_KIND],
        case(label = kinds, output = const(true)),
        fallback = const(false)
    )
    val intermittentProp = feature[OpenHikesWaterTileComposer.PROP_INTERMITTENT].asBoolean(const(false))
    val intermittentMatches = if (intermittent) intermittentProp else !intermittentProp
    return if (includeCulverts) {
        all(kindMatches, intermittentMatches)
    } else {
        all(
            kindMatches,
            intermittentMatches,
            !feature[OpenHikesWaterTileComposer.PROP_CULVERT].asBoolean(const(false))
        )
    }
}

private fun culvertFilter(kinds: List<String>): Expression<BooleanValue> = all(
    switch(
        input = feature[OpenHikesWaterTileComposer.PROP_KIND],
        case(label = kinds, output = const(true)),
        fallback = const(false)
    ),
    feature[OpenHikesWaterTileComposer.PROP_CULVERT].asBoolean(const(false))
)
