package app.openhikes.core.model

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A place on the watch's map: Web Mercator with the world one unit square, y growing southwards.
 * [x] is not wrapped, so a trail across the antimeridian stays in one piece.
 */
data class WatchMapPoint(val x: Double, val y: Double) {
    fun distanceTo(other: WatchMapPoint): Double = hypot(x - other.x, y - other.y)
}

/** What a round watch screen shows of the map: [radius], in world units, around [center]. */
data class WatchMapWindow(val center: WatchMapPoint, val radius: Double)

/** Where the picture of [square] lies: its corner and its side, in world units, [left] not wrapped. */
data class WatchMapPlacement(val square: TileAddress, val left: Double, val top: Double, val side: Double)

/**
 * The map pictures behind a [WatchTrail] on the watch, and where the trail lies on them.
 *
 * The watch has no map of its own (Google's maps take no tile overlays on Wear OS, and `:wear` has
 * no renderer): the phone draws one for it, as square pictures of the ground along the trail, and
 * the watch lays them side by side and draws the line and the hiker on top. Which pictures a trail
 * needs follows from its line alone, so phone and watch each work it out from the same points and
 * only the pictures ever cross.
 *
 * ## The pictures
 *
 * A picture is one slippy-map square ([TileAddress]), [PICTURE_PIXELS] pixels a side, laid out
 * [PICTURE_UNITS] map units wide: MapLibre's zoom is one less than the square's. A square is the
 * same picture whichever trail asks for it, so two trails on one hill share theirs.
 *
 * ## Two looks at the trail
 *
 * [overview] is the whole trail on one screen, a handful of pictures. [detail] is the ground beside
 * the line at the scale paths are read at, for following it: every square within
 * [CORRIDOR_SQUARES] of a walked stretch, which is what a round screen centered on the trail shows.
 * It starts at [FINEST_ZOOM] and goes a level coarser until at most [DETAIL_BUDGET] squares are
 * needed, as [WatchTrailPackaging] coarsens a line that would not fit. Ground crossed in a pause is
 * not trail and gets no pictures of its own.
 *
 * Measured on a 5.5 km trail over the Rigi, both looks come to 46 pictures and 360 KB, the largest
 * 15 KB.
 */
class WatchTrailMap(trail: WatchTrail) {
    private val referenceLongitude = trail.points.firstOrNull()?.longitude ?: 0.0
    private val runs = TrailRuns(trail.points.size, trail.pauseIndices)

    /** Every point of the line on the map, in the trail's order. */
    val points: List<WatchMapPoint> = trail.points.map(::place)

    /** The stretches to draw as trail, and those crossed in a pause, as indices into [points]. */
    val walkedRuns: List<IntRange> = runs.walkedRuns
    val pausedStretches: List<IntRange> = runs.pausedStretches

    /** The whole trail, with room around it for the time of day and the button. */
    val overviewWindow: WatchMapWindow = windowAround(points)

    /** The zoom of the squares of [overview], and of [detail]: the same for a very short trail. */
    val overviewZoom: Int = overviewZoom(overviewWindow)
    val detailZoom: Int

    /** The squares of each look, those the trail starts in first. */
    val overview: List<TileAddress> = squaresAround(overviewWindow, overviewZoom)
    val detail: List<TileAddress>

    init {
        // The overview's own level always fits: the whole trail is on a few of its squares.
        val fitting = (FINEST_ZOOM downTo overviewZoom).asSequence()
            .map { zoom -> zoom to corridor(zoom) }
            .firstOrNull { (_, squares) -> squares.size <= DETAIL_BUDGET }
        detailZoom = fitting?.first ?: overviewZoom
        detail = fitting?.second.orEmpty()
    }

    /** Every picture the trail needs, the overview first: a trail half sent shows where it goes. */
    val squares: List<TileAddress> = (overview + detail).distinct()

    /** The radius of the screen, in world units, when following the trail close up. */
    val closeUpRadius: Double = CLOSE_UP_SQUARES / squaresAcross(detailZoom)

    /** The pictures under [window], close up or of the whole trail, whether or not the trail needs them. */
    fun placementsIn(window: WatchMapWindow, isCloseUp: Boolean): List<WatchMapPlacement> =
        placementsAround(window, if (isCloseUp) detailZoom else overviewZoom)

    fun place(coordinate: GeoCoordinate): WatchMapPoint {
        val delta = RouteGeometry.normalizedLongitudeDelta(coordinate.longitude - referenceLongitude)
        val latitude = coordinate.latitude.coerceIn(
            -WalkShareMapView.MAXIMUM_LATITUDE,
            WalkShareMapView.MAXIMUM_LATITUDE
        )
        return WatchMapPoint(
            x = (referenceLongitude + delta + HALF_TURN) / FULL_TURN,
            y = WalkShareMapView.mercatorY(latitude)
        )
    }

    private fun corridor(zoom: Int): List<TileAddress> {
        val across = squaresAcross(zoom)
        val found = LinkedHashSet<TileAddress>()
        for (run in walkedRuns) {
            for (index in run.first until run.last) {
                val from = points[index]
                val to = points[index + 1]
                val steps = max(1, (from.distanceTo(to) * across / CORRIDOR_STEP_SQUARES).toInt() + 1)
                for (step in 0..steps) {
                    val along = step.toDouble() / steps
                    val at = WatchMapPoint(from.x + (to.x - from.x) * along, from.y + (to.y - from.y) * along)
                    found += squaresAround(WatchMapWindow(at, CORRIDOR_SQUARES / across), zoom)
                    // Past the budget the level is not used: a long line is not walked to its end.
                    if (found.size > DETAIL_BUDGET) return found.toList()
                }
            }
        }
        return found.toList()
    }

    companion object {
        /** What the pictures are drawn from, which a screen that shows one credits. */
        val CREDIT: MapAttribution = MapAttribution.forMapPictures

        /** A picture's side in pixels: 192 dp of a watch's screen, whose density is about 2. */
        const val PICTURE_PIXELS = 384

        /** A picture's side in MapLibre's density-independent units, which fixes how large names are drawn. */
        const val PICTURE_UNITS = 256

        /** Squares are laid out at MapLibre zoom 15, where footpaths and their names come in. */
        const val FINEST_ZOOM = 16

        /** Most pictures of the ground along one trail: 20 km at [FINEST_ZOOM], more of a winding one. */
        const val DETAIL_BUDGET = 160

        /** How far beside the line pictures reach, in squares: what the largest round screen shows. */
        const val CORRIDOR_SQUARES = 0.6

        /** The screen's radius close up, in squares: a 227 dp watch draws a picture pixel for pixel. */
        const val CLOSE_UP_SQUARES = 0.59

        private const val CORRIDOR_STEP_SQUARES = 0.25

        /** How much of the screen's radius the whole trail takes up. */
        private const val OVERVIEW_FILL = 0.7
        private const val HALF_TURN = 180.0
        private const val FULL_TURN = 360.0

        private const val HALF_WORLD = 0.5
        private val WholeWorld = WatchMapWindow(WatchMapPoint(HALF_WORLD, HALF_WORLD), HALF_WORLD)

        internal fun squaresAcross(zoom: Int): Double = (1L shl zoom).toDouble()

        /** The middle of [points] and the screen that holds them all; never closer than the close-up. */
        private fun windowAround(points: List<WatchMapPoint>): WatchMapWindow {
            if (points.isEmpty()) return WholeWorld
            val center = WatchMapPoint(
                x = (points.minOf { it.x } + points.maxOf { it.x }) / 2,
                y = (points.minOf { it.y } + points.maxOf { it.y }) / 2
            )
            val reach = points.maxOf { it.distanceTo(center) } / OVERVIEW_FILL
            return WatchMapWindow(center, max(reach, CLOSE_UP_SQUARES / squaresAcross(FINEST_ZOOM)))
        }

        /** The level whose pictures need the least stretching to fill [window]. */
        private fun overviewZoom(window: WatchMapWindow): Int =
            (ln(CLOSE_UP_SQUARES / window.radius) / ln(2.0)).roundToInt().coerceIn(0, FINEST_ZOOM)

        private fun squaresAround(window: WatchMapWindow, zoom: Int): List<TileAddress> =
            placementsAround(window, zoom).map { it.square }.distinct()

        /** The squares under [window]'s bounding box, west to east within north to south. */
        private fun placementsAround(window: WatchMapWindow, zoom: Int): List<WatchMapPlacement> {
            val across = squaresAcross(zoom)
            val count = 1 shl zoom
            val west = floor((window.center.x - window.radius) * across).toInt()
            val east = floor((window.center.x + window.radius) * across).toInt()
            val north = floor((window.center.y - window.radius) * across).toInt().coerceAtLeast(0)
            val south = floor((window.center.y + window.radius) * across).toInt().coerceAtMost(count - 1)
            return (north..south).flatMap { y ->
                (west..east).map { x ->
                    WatchMapPlacement(TileAddress(zoom, Math.floorMod(x, count), y), x / across, y / across, 1 / across)
                }
            }
        }
    }
}

/**
 * The squares of one map picture drawing: at most [SIDE] by [SIDE] neighbors at one zoom, drawn by
 * the phone in one go and then cut apart.
 *
 * MapLibre places names for the picture it draws. Squares drawn one by one would each place their
 * own, and a name across two of them would be cut at the seam; drawn together it is whole. A
 * [MARGIN_UNITS] rim drawn around the block and thrown away does the same for the most part between
 * blocks, since each then places its names knowing its neighbor's.
 */
data class WatchMapBlock(val squares: List<TileAddress>) {
    /** All at one zoom and inside one [SIDE] by [SIDE] cell of the grid, each valid and named once. */
    val isConsistent: Boolean
        get() = squares.isNotEmpty() &&
            squares.all { it.isValid && it.z in MINIMUM_ZOOM..WatchTrailMap.FINEST_ZOOM } &&
            squares.distinct().size == squares.size &&
            squares.map(::cellOf).distinct().size == 1

    private val left: Int get() = squares.minOf { it.x }
    private val top: Int get() = squares.minOf { it.y }

    /** The picture to draw, in pixels, its rim included. */
    val pixelWidth: Int get() = pixels((squares.maxOf { it.x } - left + 1) * WatchTrailMap.PICTURE_UNITS)
    val pixelHeight: Int get() = pixels((squares.maxOf { it.y } - top + 1) * WatchTrailMap.PICTURE_UNITS)

    /** Where [square] starts in the picture, in pixels from its left and its top. */
    fun offsetOf(square: TileAddress): Pair<Int, Int> =
        MARGIN_PIXELS + (square.x - left) * WatchTrailMap.PICTURE_PIXELS to
            MARGIN_PIXELS + (square.y - top) * WatchTrailMap.PICTURE_PIXELS

    /** The ground the picture shows, as the phone's map drawing takes it. */
    fun view(): WalkShareMapView {
        val zoom = squares.first().z
        val scale = 1.0 / (WatchTrailMap.squaresAcross(zoom) * WatchTrailMap.PICTURE_UNITS)
        return WalkShareMapView(
            card = WalkShareSize(width = units(pixelWidth), height = units(pixelHeight)),
            originX = (left * WatchTrailMap.PICTURE_UNITS - MARGIN_UNITS) * scale,
            originY = (top * WatchTrailMap.PICTURE_UNITS - MARGIN_UNITS) * scale,
            scale = scale,
            referenceLongitude = squares.first().centerCoordinate().longitude
        )
    }

    companion object {
        /** Squares along a block's side. */
        const val SIDE = 4

        /** Most squares in one block, and so in one request. */
        const val MAX_SQUARES = SIDE * SIDE

        /** The rim drawn around a block and cut away, in map units: wider than most half names. */
        const val MARGIN_UNITS = 64

        private const val MINIMUM_ZOOM = 0
        private const val CELL_SHIFT = 2
        private const val MARGIN_PIXELS = MARGIN_UNITS * WatchTrailMap.PICTURE_PIXELS / WatchTrailMap.PICTURE_UNITS

        private fun cellOf(square: TileAddress) = Triple(square.z, square.x shr CELL_SHIFT, square.y shr CELL_SHIFT)

        private fun pixels(units: Int): Int =
            (units + 2 * MARGIN_UNITS) * WatchTrailMap.PICTURE_PIXELS / WatchTrailMap.PICTURE_UNITS

        private fun units(pixels: Int): Double =
            pixels.toDouble() * WatchTrailMap.PICTURE_UNITS / WatchTrailMap.PICTURE_PIXELS

        /** [squares] in blocks, in the order each block's first square comes. */
        fun of(squares: List<TileAddress>): List<WatchMapBlock> = squares.groupBy(::cellOf).values.map(::WatchMapBlock)
    }
}
