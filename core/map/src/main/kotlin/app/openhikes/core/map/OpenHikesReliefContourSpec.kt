package app.openhikes.core.map

import app.openhikes.core.model.CARTO_ZOOM_OFFSET
import app.openhikes.core.model.ReliefContourFigures
import app.openhikes.core.model.ReliefContours
import app.openhikes.core.model.ReliefHeights
import kotlin.math.floor
import org.maplibre.compose.sources.TileCoordinate
import org.maplibre.compose.util.VisibleBounds
import org.maplibre.spatialk.geojson.BoundingBox

/**
 * Shared zoom-selection and contour-tracing specification aligning OpenHikes's 512 px
 * `CustomGeometrySource` vector contour lines with its zoom-pinned 512 px contour label bands.
 *
 * MapLibre Native selects `CustomGeometrySource` tiles with `floor(cameraZoom)` and raster tiles
 * with `round(cameraZoom + log2(512 / tileSize))`. Pinning each label raster source to a single
 * canonical zoom `[Z, Z]` at `tileSize = 512` and gating its `RasterLayer` to `[Z, Z + 1)` (or
 * `[CONTOURS_MAX_ZOOM, MAX_LAYER_ZOOM)` for the top band) guarantees that contour lines and curved
 * contour figures come from the exact same canonical `(z, x, y)` tiles and contour geometry at
 * integer zooms, fractional zooms, and overzoomed levels above [CONTOURS_MAX_ZOOM].
 */
internal object OpenHikesReliefContourSpec {
    const val CONTOUR_TILE_SIZE = 512
    const val CONTOURS_MIN_ZOOM = 12
    const val CONTOURS_MAX_ZOOM = 16
    const val LABELS_MIN_ZOOM = ReliefContourFigures.INDEX_ZOOM - CARTO_ZOOM_OFFSET
    val LABEL_ZOOM_RANGE: IntRange = LABELS_MIN_ZOOM..CONTOURS_MAX_ZOOM
    const val MAX_LAYER_ZOOM = 24f

    private const val FULL_CIRCLE_DEGREES = 360.0
    private val LONGITUDE_WRAP_SHIFTS = doubleArrayOf(-FULL_CIRCLE_DEGREES, 0.0, FULL_CIRCLE_DEGREES)

    data class LabelZoomBand(val canonicalZoom: Int, val layerMinZoom: Float, val layerMaxZoom: Float) {
        fun isVisibleAt(cameraZoom: Double): Boolean = cameraZoom >= layerMinZoom && cameraZoom < layerMaxZoom
    }

    val labelZoomBands: List<LabelZoomBand> = (LABELS_MIN_ZOOM..CONTOURS_MAX_ZOOM).map { zoom ->
        LabelZoomBand(
            canonicalZoom = zoom,
            layerMinZoom = zoom.toFloat(),
            layerMaxZoom = if (zoom == CONTOURS_MAX_ZOOM) MAX_LAYER_ZOOM else (zoom + 1).toFloat()
        )
    }

    /**
     * Canonical tile zoom requested by MapLibre Native for the 512 px contour `CustomGeometrySource`
     * at [cameraZoom], or `null` below [CONTOURS_MIN_ZOOM].
     */
    fun canonicalContourZoom(cameraZoom: Double): Int? {
        val floored = floor(cameraZoom).toInt()
        return if (floored < CONTOURS_MIN_ZOOM) null else floored.coerceAtMost(CONTOURS_MAX_ZOOM)
    }

    /**
     * Active label band at [cameraZoom], or `null` below [LABELS_MIN_ZOOM] or at/above [MAX_LAYER_ZOOM].
     */
    fun activeLabelBand(cameraZoom: Double): LabelZoomBand? = labelZoomBands.firstOrNull { it.isVisibleAt(cameraZoom) }

    /**
     * Contour interval for a canonical contour/label tile at [zoom], shared by line and figure
     * renderers so labels never appear for an interval that the contour line source does not draw.
     */
    fun interval(zoom: Int, unit: ReliefContours.Unit): ReliefContours.Interval? =
        if (zoom in CONTOURS_MIN_ZOOM..CONTOURS_MAX_ZOOM) {
            ReliefContours.Look.LIGHT.interval(zoom = zoom, unit = unit)
        } else {
            null
        }

    /**
     * Traces contour runs for [heights] using the canonical [interval] shared by lines and labels.
     */
    fun traceContours(heights: ReliefHeights, unit: ReliefContours.Unit): List<ReliefContours.Run> {
        val interval = interval(zoom = heights.tile.z, unit = unit) ?: return emptyList()
        return ReliefContours.lines(
            heights = heights,
            everyMeters = interval.everyMeters,
            indexEvery = interval.indexEvery
        )
    }

    /**
     * Returns `true` when [tile] matches the active contour zoom for [cameraZoom] and overlaps
     * [visibleBounds] (accounting for antimeridian / wrapped world longitudes).
     */
    fun isTileVisibleInViewport(tile: TileCoordinate, cameraZoom: Double, visibleBounds: VisibleBounds): Boolean =
        isTileVisibleInViewport(
            tile = tile,
            cameraZoom = cameraZoom,
            viewportBounds = BoundingBox(
                southwest = visibleBounds.southwest,
                northeast = visibleBounds.northeast
            )
        )

    fun isTileVisibleInViewport(tile: TileCoordinate, cameraZoom: Double, viewportBounds: BoundingBox): Boolean {
        val activeZoom = canonicalContourZoom(cameraZoom) ?: return false
        return tile.zoomLevel == activeZoom && boundsIntersect(tile.bounds, viewportBounds)
    }

    internal fun boundsIntersect(tileBounds: BoundingBox, viewportBounds: BoundingBox): Boolean {
        val latOverlaps = tileBounds.northeast.latitude >= viewportBounds.southwest.latitude &&
            tileBounds.southwest.latitude <= viewportBounds.northeast.latitude
        val visWest = viewportBounds.southwest.longitude
        val visEast = viewportBounds.northeast.longitude
        val tileWest = tileBounds.southwest.longitude
        val tileEast = tileBounds.northeast.longitude
        val lonOverlaps = visEast - visWest >= FULL_CIRCLE_DEGREES ||
            LONGITUDE_WRAP_SHIFTS.any { shift ->
                tileEast + shift >= visWest && tileWest + shift <= visEast
            }
        return latOverlaps && lonOverlaps
    }
}
