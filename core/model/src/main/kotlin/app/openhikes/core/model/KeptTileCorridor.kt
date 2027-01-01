package app.openhikes.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh
import kotlin.math.sqrt

/**
 * The ground around a hike's line where viewed tiles are kept: every tile that comes within
 * [bufferMeters] of the line.
 *
 * The line is cut where the hike paused, as [TrailRuns] cuts it: the gap a pause leaves (a ride, a
 * GPX `<trkseg>` break) is not trail, so the ground under it is not kept unless it lies near a
 * walked stretch. A stretch of one point keeps the circle around it.
 *
 * Distances are measured on a plane laid flat at each tile's latitude, close enough at a buffer of
 * a kilometer or two. A line across the 180° meridian runs on past ±180, and a tile is compared
 * with it from every whole turn.
 */
class KeptTileCorridor private constructor(private val chunks: List<Chunk>, val bufferMeters: Double) {
    val isEmpty: Boolean
        get() = chunks.isEmpty()

    /** Whether tile [z]/[x]/[y] comes within [bufferMeters] of a walked stretch. */
    fun contains(z: Int, x: Int, y: Int): Boolean {
        if (chunks.isEmpty() || z < 0) return false
        val tile = TileBounds.of(z, x, y)
        val turned = listOf(tile, tile.movedEast(-DEGREES_FULL_TURN), tile.movedEast(DEGREES_FULL_TURN))
        return chunks.any { chunk -> turned.any { chunk.bounds.overlaps(it) && chunk.reaches(it, bufferMeters) } }
    }

    fun contains(key: KeptTileKey): Boolean = contains(key.z, key.x, key.y)

    /** Degrees of latitude/longitude a box around the line widens by to hold the buffer. */
    private class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
        fun overlaps(tile: TileBounds): Boolean =
            south <= tile.north && north >= tile.south && west <= tile.east && east >= tile.west
    }

    /** A run of at most [CHUNK_POINTS] points from one walked stretch, with its buffered box. */
    private class Chunk(val latitudes: DoubleArray, val longitudes: DoubleArray, val bounds: Bounds) {
        fun reaches(tile: TileBounds, buffer: Double): Boolean {
            val metersPerDegreeLongitude = MAP_METERS_PER_DEGREE * cos(tile.centerLatitude * PI / DEGREES_HALF_TURN)
            val left = tile.west * metersPerDegreeLongitude
            val right = tile.east * metersPerDegreeLongitude
            val bottom = tile.south * MAP_METERS_PER_DEGREE
            val top = tile.north * MAP_METERS_PER_DEGREE
            val rect = Rect(left, bottom, right, top)
            return if (latitudes.size == 1) {
                rect.distanceTo(
                    longitudes[0] * metersPerDegreeLongitude,
                    latitudes[0] * MAP_METERS_PER_DEGREE
                ) <= buffer
            } else {
                (0 until latitudes.lastIndex).any { i ->
                    val ax = longitudes[i] * metersPerDegreeLongitude
                    val ay = latitudes[i] * MAP_METERS_PER_DEGREE
                    val bx = longitudes[i + 1] * metersPerDegreeLongitude
                    val by = latitudes[i + 1] * MAP_METERS_PER_DEGREE
                    rect.distanceToSegment(ax, ay, bx, by) <= buffer
                }
            }
        }
    }

    private class Rect(val left: Double, val bottom: Double, val right: Double, val top: Double) {
        fun contains(x: Double, y: Double): Boolean = x in left..right && y in bottom..top

        fun distanceTo(x: Double, y: Double): Double {
            val dx = max(max(left - x, 0.0), x - right)
            val dy = max(max(bottom - y, 0.0), y - top)
            return sqrt(dx * dx + dy * dy)
        }

        fun distanceToSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
            if (contains(ax, ay) || contains(bx, by) || crossesAnEdge(ax, ay, bx, by)) return 0.0
            val endpoints = min(distanceTo(ax, ay), distanceTo(bx, by))
            val corners = minOf(
                pointToSegment(left, bottom, ax, ay, bx, by),
                pointToSegment(left, top, ax, ay, bx, by),
                pointToSegment(right, bottom, ax, ay, bx, by),
                pointToSegment(right, top, ax, ay, bx, by)
            )
            return min(endpoints, corners)
        }

        private fun crossesAnEdge(ax: Double, ay: Double, bx: Double, by: Double): Boolean =
            segmentsCross(ax, ay, bx, by, left, bottom, right, bottom) ||
                segmentsCross(ax, ay, bx, by, right, bottom, right, top) ||
                segmentsCross(ax, ay, bx, by, right, top, left, top) ||
                segmentsCross(ax, ay, bx, by, left, top, left, bottom)
    }

    /** A tile's edges in degrees, from the Web Mercator pyramid. */
    private class TileBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
        val centerLatitude: Double
            get() = (south + north) / 2.0

        fun movedEast(degrees: Double) = TileBounds(south, west + degrees, north, east + degrees)

        companion object {
            fun of(z: Int, x: Int, y: Int): TileBounds {
                val n = (1 shl z).toDouble()
                return TileBounds(
                    south = latitudeOf(y + 1, n),
                    west = x / n * DEGREES_FULL_TURN - DEGREES_HALF_TURN,
                    north = latitudeOf(y, n),
                    east = (x + 1) / n * DEGREES_FULL_TURN - DEGREES_HALF_TURN
                )
            }

            private fun latitudeOf(y: Int, n: Double): Double =
                atan(sinh(PI * (1.0 - 2.0 * y / n))) * DEGREES_HALF_TURN / PI
        }
    }

    companion object {
        private const val DEGREES_HALF_TURN = 180.0
        private const val DEGREES_FULL_TURN = 360.0
        private const val CHUNK_POINTS = 64
        private const val POLAR_LATITUDE_LIMIT = 85.0

        /** The corridor around [route], cut at its pauses. Empty for a route with no points. */
        fun around(
            route: List<RouteCoordinate>,
            bufferMeters: Double = KeptTileRules.CORRIDOR_BUFFER_METERS
        ): KeptTileCorridor {
            val chunks = ArrayList<Chunk>()
            for (piece in route.toTrailRuns().pieces) {
                if (piece.isEmpty()) continue
                // Chunks share their seam point, so no leg between two chunks is lost.
                var start = piece.first
                while (true) {
                    val end = min(start + CHUNK_POINTS - 1, piece.last)
                    chunks += chunkOf(route, start, end, bufferMeters)
                    if (end >= piece.last) break
                    start = end
                }
            }
            return KeptTileCorridor(chunks, bufferMeters)
        }

        private fun chunkOf(route: List<RouteCoordinate>, start: Int, end: Int, bufferMeters: Double): Chunk {
            val count = end - start + 1
            val latitudes = DoubleArray(count) { route[start + it].latitude }
            val longitudes = DoubleArray(count) { route[start + it].longitude }
            for (index in 1 until count) {
                longitudes[index] = RouteGeometry.longitudeNear(longitudes[index], longitudes[index - 1])
            }
            val south = latitudes.min()
            val north = latitudes.max()
            val latitudePad = bufferMeters / MAP_METERS_PER_DEGREE
            val widest = min(max(abs(south), abs(north)) + latitudePad, POLAR_LATITUDE_LIMIT)
            val longitudePad = bufferMeters / (MAP_METERS_PER_DEGREE * cos(widest * PI / DEGREES_HALF_TURN))
            return Chunk(
                latitudes = latitudes,
                longitudes = longitudes,
                bounds = Bounds(
                    south = south - latitudePad,
                    west = longitudes.min() - longitudePad,
                    north = north + latitudePad,
                    east = longitudes.max() + longitudePad
                )
            )
        }

        private fun pointToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val lengthSquared = dx * dx + dy * dy
            val t = if (lengthSquared ==
                0.0
            ) {
                0.0
            } else {
                (((px - ax) * dx + (py - ay) * dy) / lengthSquared).coerceIn(0.0, 1.0)
            }
            val cx = ax + t * dx - px
            val cy = ay + t * dy - py
            return sqrt(cx * cx + cy * cy)
        }

        @Suppress("LongParameterList")
        private fun segmentsCross(
            ax: Double,
            ay: Double,
            bx: Double,
            by: Double,
            cx: Double,
            cy: Double,
            dx: Double,
            dy: Double
        ): Boolean {
            val d1 = cross(cx, cy, dx, dy, ax, ay)
            val d2 = cross(cx, cy, dx, dy, bx, by)
            val d3 = cross(ax, ay, bx, by, cx, cy)
            val d4 = cross(ax, ay, bx, by, dx, dy)
            return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0)) && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0))
        }

        @Suppress("LongParameterList")
        private fun cross(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double): Double =
            (bx - ax) * (py - ay) - (by - ay) * (px - ax)
    }
}
