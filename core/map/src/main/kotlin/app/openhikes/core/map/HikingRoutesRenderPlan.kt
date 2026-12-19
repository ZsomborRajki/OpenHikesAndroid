package app.openhikes.core.map

import app.openhikes.core.model.HikingRoutesStyle
import app.openhikes.core.model.RouteNetwork
import app.openhikes.core.model.RouteNetworkSet
import app.openhikes.core.model.RouteSquareLevel
import app.openhikes.core.model.RouteStroke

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
 * The light casing under the hiking-routes lines of one zoom band over a dark map
 * ([HikingRoutesStyle.OverDarkMap]): one MapLibre line layer over the camera zooms
 * `[minZoom, maxZoom)`, in [color], drawn for the lines whose `networks` property is a key of
 * [widthDpByMask] and as wide as its value there.
 */
internal data class HikingRouteCasingLayer(
    val id: String,
    val minZoom: Float,
    val maxZoom: Float,
    val color: Long,
    val widthDpByMask: Map<Int, Float>
) {
    /** The masks it draws, grouped by the width it draws them at, narrowest first. */
    val masksByWidthDp: List<Pair<Float, List<Int>>> = widthDpByMask.entries
        .groupBy(keySelector = { it.value }, valueTransform = { it.key })
        .toSortedMap()
        .map { (width, masks) -> width to masks.sorted() }
}

/**
 * The line layers of the hiking-routes layer over one map, each the bottom one first: [casings]
 * under every one of [strokes]. Over a light map there are no casings and the strokes are
 * Waymarked Trails' own.
 */
internal data class HikingRoutesLinePlan(
    val casings: List<HikingRouteCasingLayer>,
    val strokes: List<HikingRouteStrokeLayer>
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
 *
 * **Over a dark map the lines are cased** ([HikingRoutesStyle.OverDarkMap]), and over a light one
 * the layers are Waymarked Trails' strokes and nothing else ([linesOver]). Each zoom band's
 * casings are one line layer under all of the band's strokes, so where routes cross or share a way
 * every line lies on the one casing and none cuts another's; a hike's line, a recording's and
 * every other line the app draws come after the whole layer, so they lie on top of it. The
 * casing's width is read from a line's `networks` property, which MapLibre evaluates once as it
 * lays out a tile rather than at every frame. The bands' zooms do not overlap, so at any zoom a
 * dark map draws one line layer more than a light one, and from camera zoom 12 one or two fewer,
 * the shadows it leaves out. A stroke layer keeps its id over either map, so switching between a
 * light and a dark map only adds or takes away the casings and the shadows.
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

    /**
     * Every stroke layer over a light map, the bottom one first: each zoom band's strokes in
     * [HikingRoutesStyle]'s order.
     */
    val strokeLayers: List<HikingRouteStrokeLayer> = strokeLayersOf(HikingRoutesStyle::strokes)

    private val overLightMap = HikingRoutesLinePlan(casings = emptyList(), strokes = strokeLayers)

    private val overDarkMap = HikingRoutesLinePlan(
        casings = HikingRoutesStyle.strokeBands.mapNotNull(::casingLayer),
        strokes = strokeLayersOf(HikingRoutesStyle.OverDarkMap::strokes)
    )

    /** The line layers over a map drawn dark when [mapIsDark], whatever the phone's theme. */
    fun linesOver(mapIsDark: Boolean): HikingRoutesLinePlan = if (mapIsDark) overDarkMap else overLightMap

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

    /**
     * One layer a stroke [strokesAt] a band's slippy zoom, named by the stroke's place among
     * Waymarked Trails' strokes of the band, so a layer keeps its id over either map.
     */
    private fun strokeLayersOf(strokesAt: (Int) -> List<RouteStroke>): List<HikingRouteStrokeLayer> =
        HikingRoutesStyle.strokeBands.flatMap { band ->
            val waymarked = HikingRoutesStyle.strokes(band.first)
            strokesAt(band.first).map { stroke ->
                HikingRouteStrokeLayer(
                    id = "$LAYER_PREFIX-z${band.first}-${waymarked.indexOf(stroke)}",
                    minZoom = cameraZoom(band.first),
                    maxZoom = cameraZoomAfter(band),
                    networkMasks = RouteNetworkSet.ALL_LINE_SETS.filter(stroke::draws).map { it.bits },
                    color = stroke.color,
                    widthDp = stroke.width.toFloat(),
                    dashInWidths = stroke.dash.takeIf { it.isNotEmpty() }?.map { (it / stroke.width).toFloat() }
                )
            }
        }

    /** The casing under a band's lines over a dark map, or `null` where none of them has one. */
    private fun casingLayer(band: IntRange): HikingRouteCasingLayer? {
        val widthDpByMask = RouteNetworkSet.ALL_LINE_SETS.mapNotNull { networks ->
            HikingRoutesStyle.OverDarkMap.casingWidth(networks, band.first)?.let { networks.bits to it.toFloat() }
        }.toMap()
        if (widthDpByMask.isEmpty()) return null
        return HikingRouteCasingLayer(
            id = "$LAYER_PREFIX-z${band.first}-casing",
            minZoom = cameraZoom(band.first),
            maxZoom = cameraZoomAfter(band),
            color = HikingRoutesStyle.OverDarkMap.CASING,
            widthDpByMask = widthDpByMask
        )
    }

    private fun cameraZoom(slippyZoom: Int): Float = (slippyZoom - SLIPPY_ZOOM_OFFSET).toFloat()

    private fun cameraZoomAfter(band: IntRange): Float = minOf(cameraZoom(band.last + 1), MAX_LAYER_ZOOM)
}
