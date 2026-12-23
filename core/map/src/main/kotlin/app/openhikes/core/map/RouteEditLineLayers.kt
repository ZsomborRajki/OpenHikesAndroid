package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.MaplibreComposable

internal val CutOverlayColor = Color(0xFF8E8E93)
internal val StretchAccentColor = Color(0xFFF57C00)
internal const val CUT_WIDTH_BONUS_DP = 1.5f
internal const val STRETCH_LINE_WIDTH_DP = 7.0f
private const val CUT_OVERLAY_OPACITY = 0.85f
private const val DASH_ON_RATIO = 1.2
private const val DASH_OFF_RATIO = 1.8

/** One source of the edited line, and the zooms its layers are drawn at. */
internal class RouteEditLineSource(val key: String, val part: RouteEditLinePart, val zooms: MapZoomRange)

/**
 * One layer of the edited line, drawn from the source under [sourceKey]: in the kept line's own look for
 * [kind], or for `null` as a stroke of the editor's.
 */
internal data class RouteEditLineLayerSpec(
    val id: String,
    val sourceKey: String,
    val kind: RouteBlockLayerKind?,
    val zooms: MapZoomRange
)

/** The sources and layers the edited line takes, bottom to top, those [over] the stretch being pulled last. */
internal class RouteEditLineLayerPlan(
    val sources: List<RouteEditLineSource>,
    val under: List<RouteEditLineLayerSpec>,
    val over: List<RouteEditLineLayerSpec>
)

/**
 * Every source and layer [geometry] takes: the cut ends, then the kept line as [plan] draws it, each kind
 * of layer over the whole line before the next so that no block's casing lies on its neighbor's line, then
 * the pauses kept, and at last the picked stretch.
 */
internal fun routeEditLineLayerPlan(geometry: RouteEditGeometry, plan: WalkedRouteRenderPlan): RouteEditLineLayerPlan {
    val blocks = listOfNotNull(geometry.overview?.let { "overview" to it }) +
        geometry.blocks.mapIndexed { index, block -> "$index" to block }
    fun sources(name: String, part: (RouteEditBlock) -> RouteEditLinePart?): List<RouteEditLineSource> =
        blocks.mapNotNull { (label, block) ->
            part(block)?.let { RouteEditLineSource("$name-$label", it, block.zooms) }
        }

    fun List<RouteEditLineSource>.layers(kind: RouteBlockLayerKind? = null): List<RouteEditLineLayerSpec> = map {
        val suffix = kind?.let { "-${kind.name.lowercase()}" }.orEmpty()
        RouteEditLineLayerSpec("route-edit-${it.key}$suffix", sourceKey = it.key, kind = kind, zooms = it.zooms)
    }

    val cut = sources("cut") { it.cut }
    val kept = sources("kept") { it.kept }
    val pauses = listOfNotNull(geometry.keptPauses?.let { RouteEditLineSource("pauses", it, MapZoomRange()) })
    val picked = sources("picked") { it.picked }
    return RouteEditLineLayerPlan(
        sources = cut + kept + pauses + picked,
        under = cut.layers() + plan.walkedLayerKinds().flatMap { kept.layers(it) } +
            pauses.layers(RouteBlockLayerKind.PAUSED),
        over = picked.layers()
    )
}

/** Draws the edited line, with what [pulled] draws over the line kept and under the stretch picked. */
@Composable
@MaplibreComposable
internal fun RouteEditLineLayers(
    current: MapRouteEditOverlay,
    outline: MapLineOutline,
    pulled: @Composable () -> Unit
) {
    val lineCache = remember { RouteEditLineCache() }
    val style = remember(current.tintHex, current.borderHex, current.widthDp, current.linePattern, outline) {
        buildWalkedRouteRenderPlan(current.keptRouteStyle(), outline)
    }
    val plan = remember(current.line, current.kept, current.picked, style) {
        routeEditLineLayerPlan(lineCache.update(current.line, current.kept, current.picked), style)
    }
    val sources = plan.sources.associate { source ->
        source.key to key(source.key) { rememberGeoJsonSource(data = source.part.data) }
    }
    for (layer in plan.under) {
        key(layer.id) {
            val source = sources.getValue(layer.sourceKey)
            if (layer.kind != null) {
                RouteBlockLayer(id = layer.id, kind = layer.kind, plan = style, source = source, zooms = layer.zooms)
            } else {
                RouteEditStrokeLayer(
                    id = layer.id,
                    source = source,
                    color = CutOverlayColor,
                    widthDp = current.widthDp + CUT_WIDTH_BONUS_DP,
                    opacity = CUT_OVERLAY_OPACITY,
                    cap = LineCap.Butt,
                    zooms = layer.zooms
                )
            }
        }
    }
    pulled()
    for (layer in plan.over) {
        key(layer.id) {
            RouteEditStrokeLayer(
                id = layer.id,
                source = sources.getValue(layer.sourceKey),
                color = StretchAccentColor,
                widthDp = STRETCH_LINE_WIDTH_DP,
                dashed = true,
                zooms = layer.zooms
            )
        }
    }
}

@Composable
@MaplibreComposable
internal fun RouteEditStrokeLayer(
    id: String,
    source: GeoJsonSource,
    color: Color,
    widthDp: Float,
    opacity: Float = 1f,
    cap: LineCap = LineCap.Round,
    dashed: Boolean = false,
    zooms: MapZoomRange = MapZoomRange()
) {
    LineLayer(
        id = id,
        source = source,
        minZoom = zooms.min,
        maxZoom = zooms.max,
        color = const(color),
        width = const(widthDp.dp),
        opacity = const(opacity),
        cap = const(cap),
        join = const(LineJoin.Round),
        dasharray = if (dashed) const(listOf<Number>(DASH_ON_RATIO, DASH_OFF_RATIO)) else null
    )
}
