package app.openhikes.core.map

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteSquareLevel

/**
 * One MapLibre line layer of the hiking-routes layer: one [HikingRoutesStyle] stroke over the camera
 * zooms `[minZoom, maxZoom)`, drawn for the lines whose `networks` property is one of [networkMasks].
 */
internal data class HikingRouteStrokeLayer(
    val id: String,
    val minZoom: Float,
    val maxZoom: Float,
    val networkMasks: List<Int>,
    val color: Long,
    val widthDp: Float,
    /** MapLibre's `line-dasharray`, in multiples of the line's width, or `null` for a solid line. */
    val dashInWidths: List<Float>?
)

/**
 * One MapLibre symbol layer of the hiking-routes layer: the signs the squares placed for the
 * camera zooms `[minZoom, maxZoom)` ([HikingRoutesTileFeatures]), the routes of [minimumNetwork]
 * and up, each a point whose image is named by the feature property
 * [HikingRoutesRenderPlan.SIGN_PROPERTY], with [paddingDp] around it.
 */
internal data class HikingRouteSignLayer(
    val id: String,
    val minZoom: Float,
    val maxZoom: Float,
    val minimumNetwork: RouteNetwork,
    val paddingDp: Float
)

/**
 * How [HikingRoutesStyle]'s Waymarked Trails figures become MapLibre layers.
 *
 * **One tile pixel is one dp, one zoom deeper.** Waymarked Trails drew its look on 256-pixel tiles,
 * and the raster layer this replaces showed those tiles at `tileSize = 256`: MapLibre camera zoom
 * `z` showed the 256-pixel tiles of zoom `z + 1`, a tile pixel a dp. The vector layer keeps that
 * scale exactly, so the lines are the width hikers knew, only sharp and on every map: the figures
 * of slippy zoom `Z` are drawn at camera zooms `[Z - 1, Z)`, each tile pixel a dp, and the
 * `CustomGeometrySource`'s 512-pixel tile of zoom `t` reads the squares of [slippyZoom] `t + 1`.
 *
 * **Signs stand where the squares placed them**, at the shallowest camera zoom of their band, and
 * only spread apart as the camera zooms in. The squares keep a [HikingRoutesStyle.waymarkRule]'s
 * margin between any two signs, which MapLibre measures from both: each sign is padded by half of
 * it, so MapLibre's collision hides none the squares placed, and still settles two that crowd at a
 * square's edge, and the street names and points around them.
 */
internal object HikingRoutesRenderPlan {
    const val SLIPPY_ZOOM_OFFSET = 1
    const val MAX_LAYER_ZOOM = 24f
    const val NETWORKS_PROPERTY = "networks"
    private const val LAYER_PREFIX = "openhikes-hiking-routes"

    /** The point feature property naming a sign's image ([HikingRouteSignImage]). */
    const val SIGN_PROPERTY = "sign"

    /** The shallowest camera zoom anything is drawn at. */
    val minimumCameraZoom: Int = RouteSquareLevel.MINIMUM_ZOOM - SLIPPY_ZOOM_OFFSET

    /** The slippy zoom whose figures and squares the source's 512-pixel tile of zoom [tileZoom] draws. */
    fun slippyZoom(tileZoom: Int): Int = tileZoom + SLIPPY_ZOOM_OFFSET

    /** Every line layer, the bottom one first: each zoom band's strokes in [HikingRoutesStyle]'s order. */
    val strokeLayers: List<HikingRouteStrokeLayer> = HikingRoutesStyle.strokeBands.flatMap { band ->
        HikingRoutesStyle.strokes(band.first).mapIndexed { index, stroke ->
            HikingRouteStrokeLayer(
                id = "$LAYER_PREFIX-z${band.first}-$index",
                minZoom = cameraZoom(band.first),
                maxZoom = cameraZoomAfter(band),
                networkMasks = RouteNetworkSet.ALL_LINE_SETS.filter(stroke::draws).map { it.bits },
                color = stroke.color,
                widthDp = stroke.width.toFloat(),
                dashInWidths = stroke.dash.takeIf { it.isNotEmpty() }?.map { (it / stroke.width).toFloat() }
            )
        }
    }

    /** Every sign layer, shallowest first: one a [HikingRoutesStyle.waymarkRule] band. */
    val signLayers: List<HikingRouteSignLayer> = HikingRoutesStyle.waymarkBands.map { band ->
        val rule = HikingRoutesStyle.waymarkRule(band.first)
        HikingRouteSignLayer(
            id = "$LAYER_PREFIX-signs-z${band.first}",
            minZoom = cameraZoom(band.first),
            maxZoom = cameraZoomAfter(band),
            minimumNetwork = rule.minimumNetwork,
            paddingDp = (rule.margin / 2).toFloat() - HikingRouteSignRenderer.EDGE_DP
        )
    }

    private fun cameraZoom(slippyZoom: Int): Float = (slippyZoom - SLIPPY_ZOOM_OFFSET).toFloat()

    private fun cameraZoomAfter(band: IntRange): Float = minOf(cameraZoom(band.last + 1), MAX_LAYER_ZOOM)
}
