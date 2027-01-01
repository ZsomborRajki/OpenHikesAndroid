package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.serialization.Serializable

/**
 * Pure-JVM 2D point used by walk share route projections and card widget placement.
 */
@Serializable
data class WalkSharePoint(val x: Double, val y: Double) {
    companion object {
        val Zero = WalkSharePoint(x = 0.0, y = 0.0)
    }
}

/**
 * Pure-JVM 2D size used by walk share card layout, box clamping, and photo framing.
 */
@Serializable
data class WalkShareSize(val width: Double, val height: Double) {
    companion object {
        val Zero = WalkShareSize(width = 0.0, height = 0.0)
    }
}

/**
 * Pure-JVM 2D offset or unit direction vector used by walk share photo framing and step actions.
 */
@Serializable
data class WalkShareVector(val dx: Double, val dy: Double) {
    companion object {
        val Zero = WalkShareVector(dx = 0.0, dy = 0.0)
    }
}

/**
 * Pure-JVM axis-aligned rectangle used by walk share card boxes, the scrim under the figures, and
 * the map poster's trail frame. [y] grows downwards, as on the card.
 */
data class WalkShareRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    val minX: Double get() = x
    val maxX: Double get() = x + width
    val midX: Double get() = x + width / HALF
    val minY: Double get() = y
    val maxY: Double get() = y + height
    val midY: Double get() = y + height / HALF

    companion object {
        private const val HALF = 2.0

        /** The rectangle of [size] centered on [center]. */
        fun centered(center: WalkSharePoint, size: WalkShareSize): WalkShareRect = WalkShareRect(
            x = center.x - size.width / HALF,
            y = center.y - size.height / HALF,
            width = size.width,
            height = size.height
        )
    }
}

/**
 * The trail fitted into a unit square `[0, 1] x [0, 1]` (north up, y growing downwards) together
 * with the walk's covered stretches projected into the exact same square.
 *
 * Pause and GPX `<trkseg>` boundaries split [trail] into separate walked runs so paused transfers
 * are never bridged, and lone fixes between pauses are neither drawn nor included in the bounds.
 */
data class WalkShareRouteShape(val trail: List<List<WalkSharePoint>>, val walked: List<List<WalkSharePoint>>) {
    companion object {
        val Empty = WalkShareRouteShape(trail = emptyList(), walked = emptyList())

        /**
         * Minimum Euclidean distance in unit-square space between consecutive kept points.
         */
        const val MINIMUM_STEP = 0.002
        private const val MINIMUM_COS_LATITUDE = 0.15
        private const val HALF_TURN_DEGREES = 180.0
        private const val HALF_FACTOR = 2.0

        /**
         * Fits [trail]'s walked runs and [walked] stretches into one unit square using
         * antimeridian-safe equirectangular bounds around the trail's middle latitude.
         */
        fun fit(
            trail: List<GeoCoordinate>,
            walked: List<List<GeoCoordinate>>,
            runs: TrailRuns? = null
        ): WalkShareRouteShape {
            val cut = runs?.takeIf { it.pointCount == trail.size }
                ?: TrailRuns(pointCount = trail.size, pauseIndices = emptyList())
            val lines = cut.walkedRuns.map { range -> trail.subList(range.first, range.last + 1) }
            val bounds = LibraryFootprint.fromCoordinates(lines.flatten()) ?: return Empty

            val midLatitudeRad = (bounds.southLat + bounds.northLat) / HALF_FACTOR * PI / HALF_TURN_DEGREES
            val cosLatitude = max(cos(midLatitudeRad), MINIMUM_COS_LATITUDE)
            val width = bounds.lonSpan * cosLatitude
            val height = bounds.northLat - bounds.southLat
            val middleLongitude = bounds.westLon + bounds.lonSpan / HALF_FACTOR
            val span = max(width, height)
            val scale = if (span > 0.0) 1.0 / span else 0.0
            val originX = (1.0 - width * scale) / HALF_FACTOR
            val originY = (1.0 - height * scale) / HALF_FACTOR
            val halfLonSpan = bounds.lonSpan / HALF_FACTOR

            fun project(coordinate: GeoCoordinate): WalkSharePoint {
                val deltaLon = RouteGeometry.normalizedLongitudeDelta(coordinate.longitude - middleLongitude)
                return WalkSharePoint(
                    x = originX + (deltaLon + halfLonSpan) * cosLatitude * scale,
                    y = originY + (bounds.northLat - coordinate.latitude) * scale
                )
            }

            val projectedTrail = lines.map { line -> thin(line.map(::project)) }
            val projectedWalked = walked
                .map { stretch -> thin(stretch.map(::project)) }
                .filter { it.size > 1 }
            return WalkShareRouteShape(trail = projectedTrail, walked = projectedWalked)
        }

        /**
         * Builds the share shape for [walk] along [profile], drawing covered stretches only when
         * [trailMatchesWalk] confirms the route has not changed since the walk.
         */
        fun fromProfile(profile: RouteProfile?, walk: HikeWalk, trailMatchesWalk: Boolean): WalkShareRouteShape {
            if (profile == null) return Empty
            val stretches = if (trailMatchesWalk) {
                profile.coveredPolylineSegments(walk.coverage.ranges)
            } else {
                emptyList()
            }
            return fit(trail = profile.coordinates, walked = stretches, runs = profile.trailRuns)
        }

        /**
         * Removes interior points closer than [MINIMUM_STEP] to the last kept point while always
         * preserving both endpoints.
         */
        fun thin(points: List<WalkSharePoint>): List<WalkSharePoint> {
            if (points.size <= 2) return points
            val kept = ArrayList<WalkSharePoint>(points.size)
            kept.add(points.first())
            for (index in 1 until points.lastIndex) {
                val point = points[index]
                val previous = kept.last()
                if (hypot(point.x - previous.x, point.y - previous.y) >= MINIMUM_STEP) {
                    kept.add(point)
                }
            }
            kept.add(points.last())
            return kept
        }
    }
}

/**
 * One metric the walk share stats box can display.
 *
 * [rawValue] is a persistent storage contract shared with remembered layout serialization.
 */
@Serializable
enum class WalkShareStat(val rawValue: String) {
    ASCENT("ascent"),
    COMPLETION("completion"),
    DESCENT("descent"),
    DISTANCE("distance"),
    SPEED("speed"),
    TIME("time");

    companion object {
        /**
         * Canonical order used in the Figures picker and printed in the stats box.
         *
         * The walk's date is not one of them: it is printed under the trail's name, where a date
         * belongs, and costs none of the four places — see [WalkShareLayout.showsDate].
         */
        val menuOrder: List<WalkShareStat> = listOf(DISTANCE, ASCENT, TIME, SPEED, DESCENT, COMPLETION)

        /**
         * Maximum figures printed simultaneously on the stats box.
         */
        const val MAXIMUM_SHOWN = 4

        val defaultShown: List<WalkShareStat> = listOf(DISTANCE, ASCENT, TIME, SPEED)

        fun fromStoredId(rawValue: String?): WalkShareStat? = entries.firstOrNull { it.rawValue == rawValue }
    }
}

/**
 * Walk-specific figures printed on a share card.
 *
 * Every value reflects the walk itself (covered distance, directed climb along covered stretches,
 * average speed over active clock) rather than the full trail. [coveredMeters] is the ground
 * covered, a stretch walked there and back counted once; [walkedMeters] is the length walked, both
 * ways counted, and is what the speed divides. When [ascentMeters] / [descentMeters]
 * are `null` (route has no elevation or changed since the walk), those figures are omitted rather
 * than printed as dashes. [title] is the hike's own, blank for a hike that has none: the card then
 * names it in the reader's language.
 */
data class WalkShareFigures(
    val title: String,
    val coveredMeters: Double,
    val walkedMeters: Double,
    val activeSeconds: Double,
    val ascentMeters: Double?,
    val descentMeters: Double?,
    val completion: Double,
    val startedAtEpochMillis: Long
) {
    /**
     * [walkedMeters] divided by active walking duration, or `null` when either is non-positive.
     */
    val averageMetersPerSecond: Double?
        get() = if (activeSeconds > 0.0 && walkedMeters > 0.0) walkedMeters / activeSeconds else null

    companion object {
        /**
         * Computes [WalkShareFigures] for [walk]. Pass `profile = null` when the hike's route has
         * changed since [walk] so climb is withheld rather than measured along another geometry.
         */
        fun from(walk: HikeWalk, title: String, profile: RouteProfile?): WalkShareFigures {
            val coverage = walk.coverage
            val climb = profile?.climb(coverage)
            return WalkShareFigures(
                title = title,
                coveredMeters = coverage.coveredMeters,
                walkedMeters = coverage.walkedMeters,
                activeSeconds = walk.activeSeconds,
                ascentMeters = climb?.gainMeters,
                descentMeters = climb?.lossMeters,
                completion = walk.coveredFraction,
                startedAtEpochMillis = walk.startedAtEpochMillis
            )
        }
    }
}

/**
 * Selects which of a hike's photographs may back a walk's share card.
 *
 * Walk photographs (captured between the walk's start and end) come first, followed by the hike's
 * remaining photographs in chronological order. Place-only markers and Wikimedia Commons licensed
 * copies are excluded because the rendered card does not carry third-party CC attribution.
 */
object WalkShareOfferedPhotos {
    fun select(photos: List<HikePhoto>, walkStartedAtMillis: Long, walkEndedAtMillis: Long): List<HikePhoto> {
        val spanEnd = max(walkStartedAtMillis, walkEndedAtMillis)
        val walked = ArrayList<HikePhoto>(photos.size)
        val others = ArrayList<HikePhoto>(photos.size)
        for (photo in photos) {
            if (photo.recordsPlaceOnly || photo.license != null) continue
            if (photo.capturedAtEpochMillis in walkStartedAtMillis..spanEnd) {
                walked.add(photo)
            } else {
                others.add(photo)
            }
        }
        return walked + others
    }
}
