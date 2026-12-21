package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.util.MaplibreComposable

private const val TREES = "trees"
private const val FIRST_CROWN = 15
private const val FIRST_TRUNK = 17
private const val RADIUS_SCALE = 0.5f
private val CROWN_WIDTHS = listOf(FIRST_CROWN to 2.5.dp, 16 to 5.dp, 17 to 10.dp, 18 to 15.dp, 19 to 30.dp)
private val TRUNK_RADII = listOf(FIRST_TRUNK to 1.dp, 18 to 1.5.dp, 19 to 3.dp)
private const val CROWN_OPACITY = 0.6f
private const val TRUNK_OPACITY = 0.4f

/**
 * Individual trees and rows in the extras, distinct from the repeating forest pattern. The
 * widths follow Carto at the same ground scale (a 512-dp MapLibre tile is one zoom ahead of
 * a 256-pixel Carto tile). Draw under paths so even a closely planted avenue stays walkable.
 */
@Composable
@MaplibreComposable
internal fun OpenHikesTreeLayers(source: VectorSource, palette: OpenHikesVectorPalette) {
    val tree = feature["kind"] eq const("tree")
    LineLayer(
        id = "openhikes-tree-rows",
        source = source,
        sourceLayer = TREES,
        minZoom = FIRST_CROWN.toFloat(),
        filter = feature["kind"] eq const("tree_row"),
        color = const(palette.treeCrown),
        opacity = const(CROWN_OPACITY),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
        width = crownWidth(1f)
    )
    CircleLayer(
        id = "openhikes-tree-crowns",
        source = source,
        sourceLayer = TREES,
        minZoom = FIRST_CROWN.toFloat(),
        filter = tree,
        color = const(palette.treeCrown),
        opacity = const(CROWN_OPACITY),
        radius = crownWidth(RADIUS_SCALE)
    )
    CircleLayer(
        id = "openhikes-tree-trunks",
        source = source,
        sourceLayer = TREES,
        minZoom = FIRST_TRUNK.toFloat(),
        filter = tree,
        color = const(palette.treeTrunk),
        opacity = const(TRUNK_OPACITY),
        radius = interpolate(
            type = linear(),
            input = zoom(),
            stops = TRUNK_RADII.map { (zoom, radius) -> zoom to const(radius) }.toTypedArray()
        )
    )
}

private fun crownWidth(scale: Float) = interpolate(
    type = linear(),
    input = zoom(),
    stops = CROWN_WIDTHS.map { (zoom, width) -> zoom to const(width * scale) }.toTypedArray()
)
