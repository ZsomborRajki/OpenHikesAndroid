package app.openhikes.core.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.or
import org.maplibre.compose.expressions.value.BooleanValue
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
private const val OVERVIEW_KEY = "overview"

private val KeptRoles = setOf(RouteEditRole.KEPT, RouteEditRole.KEPT_WITHOUT_ARROWS)

/**
 * One layer of the edited line, over the lines of [roles] in the source under [sourceKey]: in the kept
 * line's own look for [kind], or for `null` as a stroke of the editor's.
 */
internal data class RouteEditLineLayerSpec(
    val id: String,
    val sourceKey: String,
    val kind: RouteBlockLayerKind?,
    val roles: Set<RouteEditRole>,
    val zooms: MapZoomRange
)

/** The sources and layers the edited line takes, bottom to top, those [over] the stretch being pulled last. */
internal class RouteEditLineLayerPlan(
    val sources: Map<String, RouteEditBlock>,
    val under: List<RouteEditLineLayerSpec>,
    val over: List<RouteEditLineLayerSpec>
)

/**
 * Every source and layer [geometry] takes: the cut ends, then the kept line as [plan] draws it, each kind
 * of layer over the whole line before the next so that no block's casing lies on its neighbor's line, then
 * the pauses kept, and at last, while a stretch is picked, that one.
 *
 * A block has the same layers whatever of it is kept, those with nothing to draw included, so that no
 * layer goes before the source has the lines that take its place. MapLibre makes nothing for a layer
 * its filter leaves empty.
 */
internal fun routeEditLineLayerPlan(
    geometry: RouteEditGeometry,
    plan: WalkedRouteRenderPlan,
    isPicking: Boolean
): RouteEditLineLayerPlan {
    val sources = listOfNotNull(geometry.overview?.let { OVERVIEW_KEY to it }) +
        geometry.blocks.mapIndexed { index, block -> "$index" to block }

    fun layers(
        name: String,
        roles: Set<RouteEditRole>,
        kind: RouteBlockLayerKind? = null,
        over: List<Pair<String, RouteEditBlock>> = sources
    ) = over.map { (key, block) ->
        RouteEditLineLayerSpec("route-edit-$name-$key", key, kind = kind, roles = roles, zooms = block.stretch.zooms)
    }

    val kept = plan.walkedLayerKinds().flatMap { kind ->
        val roles = if (kind == RouteBlockLayerKind.CHEVRONS) setOf(RouteEditRole.KEPT) else KeptRoles
        layers("kept-${kind.name.lowercase()}", roles, kind)
    }
    val arrowsCloseUp = geometry.overview?.takeIf { plan.chevronSpec != null }?.let {
        RouteEditLineLayerSpec(
            id = "route-edit-arrows",
            sourceKey = OVERVIEW_KEY,
            kind = RouteBlockLayerKind.CHEVRONS,
            roles = setOf(RouteEditRole.ARROWS),
            zooms = geometry.blocks.first().stretch.zooms
        )
    }
    val withPauses = sources.filter { (_, block) -> block.stretch.pauses.isNotEmpty() }
    return RouteEditLineLayerPlan(
        sources = sources.toMap(),
        under = layers("cut", setOf(RouteEditRole.CUT)) + kept + listOfNotNull(arrowsCloseUp) +
            layers("paused", setOf(RouteEditRole.PAUSED), RouteBlockLayerKind.PAUSED, over = withPauses),
        over = if (isPicking) layers("picked", setOf(RouteEditRole.PICKED)) else emptyList()
    )
}

/** Leaves a layer the lines of [roles] alone. */
private fun filterOf(roles: Set<RouteEditRole>): Expression<BooleanValue> =
    roles.map { feature[ROUTE_EDIT_ROLE_PROPERTY].asString() eq const(it.name) }.reduce { a, b -> a or b }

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
        val geometry = lineCache.update(current.line, current.kept, current.picked)
        routeEditLineLayerPlan(geometry, style, isPicking = current.picked != null)
    }
    val sources = plan.sources.mapValues { (name, block) -> key(name) { rememberGeoJsonSource(data = block.data) } }
    for (layer in plan.under) {
        key(layer.id) {
            val source = sources.getValue(layer.sourceKey)
            val filter = remember(layer.roles) { filterOf(layer.roles) }
            if (layer.kind != null) {
                RouteBlockLayer(
                    id = layer.id,
                    kind = layer.kind,
                    plan = style,
                    source = source,
                    zooms = layer.zooms,
                    filter = filter
                )
            } else {
                RouteEditStrokeLayer(
                    id = layer.id,
                    source = source,
                    color = CutOverlayColor,
                    widthDp = current.widthDp + CUT_WIDTH_BONUS_DP,
                    opacity = CUT_OVERLAY_OPACITY,
                    cap = LineCap.Butt,
                    zooms = layer.zooms,
                    filter = filter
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
                zooms = layer.zooms,
                filter = remember(layer.roles) { filterOf(layer.roles) }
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
    zooms: MapZoomRange = MapZoomRange(),
    filter: Expression<BooleanValue>? = null
) {
    LineLayer(
        id = id,
        source = source,
        filter = filter,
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
