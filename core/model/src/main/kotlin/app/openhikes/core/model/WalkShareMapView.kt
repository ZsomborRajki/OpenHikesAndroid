package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * The trail as coordinates, which a share card's real map is drawn under: one line per walked run
 * of the trail, nothing across a pause or a GPX `<trkseg>` break, and the stretches the walk covered.
 * The geographic twin of [WalkShareRouteShape], cut the same way.
 */
data class WalkShareMapTrack(val lines: List<List<GeoCoordinate>>, val walked: List<List<GeoCoordinate>>) {
    val isEmpty: Boolean
        get() = lines.none { it.size > 1 }

    companion object {
        val Empty = WalkShareMapTrack(lines = emptyList(), walked = emptyList())

        /**
         * [walk] along [profile], with covered stretches only when [trailMatchesWalk] confirms the
         * route has not changed since the walk, as [WalkShareRouteShape.fromProfile] has them.
         */
        fun fromProfile(profile: RouteProfile?, walk: HikeWalk, trailMatchesWalk: Boolean): WalkShareMapTrack {
            if (profile == null) return Empty
            val trail = profile.coordinates
            val runs = profile.trailRuns.takeIf { it.pointCount == trail.size }
                ?: TrailRuns(pointCount = trail.size, pauseIndices = emptyList())
            val lines = runs.walkedRuns.map { range -> trail.subList(range.first, range.last + 1) }
            val walked = if (trailMatchesWalk) {
                profile.coveredPolylineSegments(walk.coverage.ranges).filter { it.size > 1 }
            } else {
                emptyList()
            }
            return WalkShareMapTrack(lines = lines, walked = walked)
        }
    }
}

/**
 * The ground a share card's map shows, flat and north up, on a reference card of [card] units
 * ([WalkShareLayout.REFERENCE_WIDTH] across, one unit a map's density-independent pixel).
 *
 * Positions are Web Mercator, as a MapLibre map draws them: the world is one unit square, [originX]
 * and [originY] are where the card's top-left corner falls on it, and [scale] is world per card unit.
 * The trail fills [trailFrame] along its tighter side and is centered in it, as the drawn poster has
 * it, so the figures and the wordmark keep their room, and the map's credit too.
 *
 * The map shows no more ground than that frame needs, or [MINIMUM_SPAN_METERS] across it for a
 * short walk: never a wider view round the trail than the card has room for.
 */
data class WalkShareMapView(
    val card: WalkShareSize,
    val originX: Double,
    val originY: Double,
    val scale: Double,
    private val referenceLongitude: Double
) {
    /** The coordinate under the card's middle, where a map's camera points. */
    val center: GeoCoordinate
        get() {
            val x = originX + card.width / HALF * scale
            val y = originY + card.height / HALF * scale
            return GeoCoordinate(
                latitude = latitudeAt(y).coerceIn(-MAXIMUM_LATITUDE, MAXIMUM_LATITUDE),
                longitude = RouteGeometry.normalizedLongitude(x * FULL_TURN - HALF_TURN)
            )
        }

    /**
     * The MapLibre zoom that draws the world at [scale]: a 512-unit world square at zoom 0, twice
     * as wide at each zoom after.
     */
    val zoom: Double
        get() = log2(1.0 / (scale * MAPLIBRE_WORLD_UNITS))

    /** Where [coordinate] falls on the card, in its units. */
    fun project(coordinate: GeoCoordinate): WalkSharePoint {
        val delta = RouteGeometry.normalizedLongitudeDelta(coordinate.longitude - referenceLongitude)
        val x = (referenceLongitude + delta + HALF_TURN) / FULL_TURN
        return WalkSharePoint(x = (x - originX) / scale, y = (mercatorY(coordinate.latitude) - originY) / scale)
    }

    /**
     * The map squares at [zoom] the card covers, west to east and north to south, or `null` when
     * they are more than [MAXIMUM_SQUARES] (a trail across a continent), which are not listed.
     */
    fun squares(zoom: Int): List<TileAddress>? {
        val z = zoom.coerceIn(0, TileAddress.MAX_ZOOM)
        val count = 1 shl z
        val left = floor(originX * count).toInt()
        val right = floor((originX + card.width * scale) * count).toInt()
        val top = floor(originY * count).toInt().coerceIn(0, count - 1)
        val bottom = floor((originY + card.height * scale) * count).toInt().coerceIn(0, count - 1)
        val columns = (right - left + 1).coerceAtMost(count)
        if (columns.toLong() * (bottom - top + 1) > MAXIMUM_SQUARES) return null
        return (left until left + columns).flatMap { x ->
            (top..bottom).map { y -> TileAddress(z = z, x = Math.floorMod(x, count), y = y) }
        }
    }

    /** [lines] on the card, scaled by [factor], with points closer than [minimumStep] left out. */
    fun place(lines: List<List<GeoCoordinate>>, factor: Double, minimumStep: Double): List<List<WalkSharePoint>> =
        lines.map { line ->
            val placed = line.map { coordinate ->
                val point = project(coordinate)
                WalkSharePoint(x = point.x * factor, y = point.y * factor)
            }
            thin(placed, minimumStep)
        }.filter { it.size > 1 }

    companion object {
        /** The least ground the map shows across the trail's frame, so a walk round a field is not a hedge. */
        const val MINIMUM_SPAN_METERS = 600.0

        /** A MapLibre world's width at zoom 0, in its density-independent pixels. */
        const val MAPLIBRE_WORLD_UNITS = 512.0

        /** The equator's length on the Web Mercator sphere. */
        const val EQUATOR_METERS = 40_075_016.686

        /**
         * How far down the card a real map's credit reaches, in card units: three lines of the
         * figures' caption size on a dark band. The trail stays below it.
         */
        const val CREDIT_DEPTH = 52.0

        /** The most map squares [squares] lists. */
        const val MAXIMUM_SQUARES = 64

        /** Where Web Mercator ends. */
        const val MAXIMUM_LATITUDE = 85.051_128_78

        private const val HALF = 2.0
        private const val HALF_TURN = 180.0
        private const val FULL_TURN = 360.0
        private const val QUARTER_PI = PI / 4.0

        /**
         * The map for [track] on a card of [format], or `null` for a track with no line to draw.
         * Measured from the trail's west edge by its eastward span, so a trail across the
         * antimeridian is the few kilometers it covers.
         */
        fun around(track: WalkShareMapTrack, format: WalkShareFormat): WalkShareMapView? {
            val drawn = track.lines.filter { it.size > 1 }
            val box = LibraryFootprint.fromCoordinates(drawn.flatten()) ?: return null
            val card = WalkShareSize(
                width = WalkShareLayout.REFERENCE_WIDTH,
                height = WalkShareLayout.REFERENCE_WIDTH / format.aspect
            )
            return fitting(box, card, trailFrame(card))
        }

        /** The same north-up camera for a share card or a widget with its own room for the line. */
        internal fun fitting(box: LibraryFootprint, card: WalkShareSize, frame: WalkShareRect): WalkShareMapView {
            val north = mercatorY(box.northLat.coerceIn(-MAXIMUM_LATITUDE, MAXIMUM_LATITUDE))
            val south = mercatorY(box.southLat.coerceIn(-MAXIMUM_LATITUDE, MAXIMUM_LATITUDE))
            val west = (box.westLon + HALF_TURN) / FULL_TURN
            val width = box.lonSpan / FULL_TURN
            val height = south - north
            val middleLatitude = (box.southLat + box.northLat) / HALF
            val cosine = max(cos(middleLatitude * PI / HALF_TURN), MINIMUM_COSINE)
            val minimumSpan = MINIMUM_SPAN_METERS / (EQUATOR_METERS * cosine)
            val scale = max(
                max(width / frame.width, height / frame.height),
                minimumSpan / min(frame.width, frame.height)
            )
            return WalkShareMapView(
                card = card,
                originX = west + width / HALF - frame.midX * scale,
                originY = north + height / HALF - frame.midY * scale,
                scale = scale,
                referenceLongitude = box.westLon + box.lonSpan / HALF
            )
        }

        private const val MINIMUM_COSINE = 0.01

        /**
         * Where on [card] the trail is fitted under a real map: the poster's frame
         * ([WalkShareMapPoster.trailFrame]), its top lowered to clear the credit ([CREDIT_DEPTH])
         * where the card is too short for the two to miss each other (a square or 4:5 card).
         */
        fun trailFrame(card: WalkShareSize): WalkShareRect {
            val poster = WalkShareMapPoster.trailFrame(card)
            return if (poster.y >= CREDIT_DEPTH) {
                poster
            } else {
                poster.copy(y = CREDIT_DEPTH, height = poster.maxY - CREDIT_DEPTH)
            }
        }

        /** [latitude] on the Web Mercator world square, 0 at its top. */
        fun mercatorY(latitude: Double): Double {
            val radians = latitude * PI / HALF_TURN
            return (1.0 - ln(tan(QUARTER_PI + radians / HALF)) / PI) / HALF
        }

        private fun latitudeAt(y: Double): Double =
            (HALF * atan(exp(PI * (1.0 - HALF * y))) - PI / HALF) * HALF_TURN / PI

        private fun thin(points: List<WalkSharePoint>, minimumStep: Double): List<WalkSharePoint> {
            if (points.size <= 2) return points
            val kept = ArrayList<WalkSharePoint>(points.size)
            kept.add(points.first())
            for (index in 1 until points.lastIndex) {
                val point = points[index]
                val previous = kept.last()
                if (hypot(point.x - previous.x, point.y - previous.y) >= minimumStep) kept.add(point)
            }
            kept.add(points.last())
            return kept
        }
    }
}

/**
 * Which of the OpenHikes maps a share card's picture is drawn in: the dark one when the hiker's map
 * is dark, the light one otherwise. Only the OpenHikes maps are drawn into a picture that leaves the
 * app, as their data's licenses allow with the credit [WalkShareMapCredit] prints on the card.
 */
enum class WalkShareMapLook {
    LIGHT,
    DARK;

    companion object {
        fun forMapStyle(styleId: String): WalkShareMapLook = when (styleId) {
            MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK -> DARK
            else -> LIGHT
        }
    }
}

/**
 * The credit a share card on a real map prints on itself, because the picture leaves the app with
 * no link beside it: each source of [attribution] in the wording its terms ask for a picture with no
 * link ([MapAttributionCredit.printedText]), one to a line. Provider names, never translated.
 */
object WalkShareMapCredit {
    fun text(attribution: MapAttribution): String = attribution.printedLines.joinToString(separator = "\n")
}
