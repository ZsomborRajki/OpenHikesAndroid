package app.openhikes.core.common.vectortile

import app.openhikes.core.model.TileAddress
import kotlin.math.roundToLong
import kotlin.math.sign

/**
 * Draws a deeper tile from one of its ancestors, as MapLibre overzooms a source past its deepest
 * zoom, for a vector source asked for a tile it does not hold but holds the ground above.
 *
 * Every feature's geometry is scaled by `2^dz`, moved so the child's corner is the origin, and
 * clipped to the child's square plus a buffer of [BUFFER_FRACTION] of the extent, the way a tile
 * server cuts its own tiles:
 *
 * - points outside the buffered square are left out;
 * - lines are cut where they cross its edge, a line that leaves and comes back becoming several
 *   parts, so nothing of the parent's far side reaches the child;
 * - each polygon ring is clipped on its own (Sutherland–Hodgman against the square, which keeps a
 *   ring's winding), so exteriors stay exteriors and holes stay holes. A ring that clips away is
 *   dropped, and an exterior's holes go with it.
 *
 * Clipping is not only tidiness: MapLibre holds tile coordinates as 16-bit integers, and a parent
 * four zooms up scaled by 16 reaches far past them, so an unclipped feature would wrap around and
 * draw spikes across the map. Properties, ids and layer extents are kept. A layer with nothing near
 * the child stays, empty. Features of unknown geometry type have no geometry to cut and are left out.
 */
object MvtOverzoom {
    /** How far past the child's edge geometry is kept, as a fraction of the extent. */
    private const val BUFFER_FRACTION = 1.0 / 16.0
    private const val CMD_CLOSE_PATH = 7
    private const val MIN_LINE_POINTS = 2
    private const val MIN_RING_POINTS = 3

    /**
     * [child]'s part of [parentBytes], the tile [parent] holds. [parent] must be an ancestor of
     * [child]; a tile that is not (or the same tile) comes back as it was.
     *
     * @throws MapboxVectorTileException when [parentBytes] does not decode as a vector tile.
     */
    fun childOf(parentBytes: ByteArray, parent: TileAddress, child: TileAddress): ByteArray {
        val dz = child.z - parent.z
        if (dz <= 0 || child.overzoomedTo(parent.z) != parent) return parentBytes
        val tile = MapboxVectorTile.decode(parentBytes)
        val layers = tile.layers.mapValues { (_, layer) ->
            val frame = ChildFrame(
                scale = (1L shl dz).toDouble(),
                offsetX = ((child.x.toLong() - (parent.x.toLong() shl dz)) * layer.extent).toDouble(),
                offsetY = ((child.y.toLong() - (parent.y.toLong() shl dz)) * layer.extent).toDouble(),
                min = -layer.extent * BUFFER_FRACTION,
                max = layer.extent * (1.0 + BUFFER_FRACTION)
            )
            layer.copy(features = layer.features.mapNotNull { feature -> cut(feature, frame) })
        }
        return MapboxVectorTile.encode(MapboxVectorTile(layers))
    }

    private fun cut(feature: MvtFeature, frame: ChildFrame): MvtFeature? {
        val geometry = when (feature.type) {
            MvtGeometryType.POINT -> cutPoints(feature.geometry, frame)
            MvtGeometryType.LINE_STRING -> cutLines(feature.geometry, frame)
            MvtGeometryType.POLYGON -> cutPolygons(feature.geometry, frame)
            MvtGeometryType.UNKNOWN -> null
        }
        return geometry?.takeIf { it.isNotEmpty() }?.let {
            MvtFeature(type = feature.type, properties = feature.properties, geometry = it, id = feature.id)
        }
    }

    private fun cutPoints(geometry: IntArray, frame: ChildFrame): IntArray? {
        val kept = ArrayList<MvtPoint>()
        MvtGeometryCodec.walk(geometry) { command, x, y ->
            if (command != CMD_CLOSE_PATH) {
                val px = frame.x(x)
                val py = frame.y(y)
                if (frame.contains(px, py)) kept.add(MvtPoint(px.roundToInt(), py.roundToInt()))
            }
        }
        if (kept.isEmpty()) return null
        val out = ArrayList<Int>(kept.size * 2 + 1)
        out.add(MvtGeometryCodec.command(1, kept.size))
        var cursorX = 0
        var cursorY = 0
        for (point in kept) {
            out.add(zigZag(point.x - cursorX))
            out.add(zigZag(point.y - cursorY))
            cursorX = point.x
            cursorY = point.y
        }
        return out.toIntArray()
    }

    private fun cutLines(geometry: IntArray, frame: ChildFrame): IntArray? {
        val parts = MvtGeometryCodec.decodeLines(geometry).flatMap { line -> clipLine(line, frame) }
        return MvtGeometryCodec.encodeLines(parts).takeIf { it.isNotEmpty() }
    }

    /** [line] in the child's frame, cut into the parts that lie inside its buffered square. */
    private fun clipLine(line: List<MvtPoint>, frame: ChildFrame): List<List<MvtPoint>> {
        val parts = ArrayList<List<MvtPoint>>()
        val current = ArrayList<MvtPoint>()
        fun endPart() {
            if (current.size >= MIN_LINE_POINTS) parts.add(current.toList())
            current.clear()
        }
        for (i in 0 until line.lastIndex) {
            val segment = frame.clipSegment(
                ax = frame.x(line[i].x),
                ay = frame.y(line[i].y),
                bx = frame.x(line[i + 1].x),
                by = frame.y(line[i + 1].y)
            )
            if (segment == null) {
                endPart()
            } else {
                current.addDistinct(segment.start)
                current.addDistinct(segment.end)
                if (segment.leaves) endPart()
            }
        }
        endPart()
        return parts
    }

    private fun cutPolygons(geometry: IntArray, frame: ChildFrame): IntArray? {
        val out = ArrayList<Int>()
        val cursor = intArrayOf(0, 0)
        var exteriorSign = 0
        var exteriorKept = false
        for (ring in closedRings(geometry)) {
            val sign = MvtGeometryCodec.twiceSignedArea(ring).sign
            // The first ring's winding is the exterior's, as MapLibre classifies rings.
            if (exteriorSign == 0) exteriorSign = sign
            val isExterior = sign == exteriorSign
            // A zero-area ring is nothing, and a hole whose exterior clipped away is in nothing.
            val clipped = if (sign != 0 && (isExterior || exteriorKept)) frame.clipRing(ring) else null
            val kept = clipped != null && MvtGeometryCodec.twiceSignedArea(clipped).sign == sign
            if (isExterior) exteriorKept = kept
            if (kept) {
                MvtGeometryCodec.appendMoveAndLine(out, clipped, cursor)
                out.add(MvtGeometryCodec.command(CMD_CLOSE_PATH, 1))
            }
        }
        return out.takeIf { it.isNotEmpty() }?.toIntArray()
    }

    /** Each ring of a polygon geometry, in order, without its closing point. */
    private fun closedRings(geometry: IntArray): List<List<MvtPoint>> {
        val rings = ArrayList<List<MvtPoint>>()
        val current = ArrayList<MvtPoint>()
        MvtGeometryCodec.walk(geometry) { command, x, y ->
            if (command == CMD_CLOSE_PATH) {
                MvtGeometryCodec.cleanRing(current)?.let(rings::add)
                current.clear()
            } else {
                if (command == 1 && current.isNotEmpty()) {
                    MvtGeometryCodec.cleanRing(current)?.let(rings::add)
                    current.clear()
                }
                current.add(MvtPoint(x, y))
            }
        }
        MvtGeometryCodec.cleanRing(current)?.let(rings::add)
        return rings
    }

    /** The child's square in the parent's units scaled to the child's, with its buffer. */
    private class ChildFrame(
        private val scale: Double,
        private val offsetX: Double,
        private val offsetY: Double,
        private val min: Double,
        private val max: Double
    ) {
        fun x(parentX: Int): Double = parentX * scale - offsetX

        fun y(parentY: Int): Double = parentY * scale - offsetY

        fun contains(x: Double, y: Double): Boolean = x in min..max && y in min..max

        /** The part of segment a→b inside the square (Liang–Barsky), or `null` when none is. */
        @Suppress("ReturnCount")
        fun clipSegment(ax: Double, ay: Double, bx: Double, by: Double): ClippedSegment? {
            val dx = bx - ax
            val dy = by - ay
            var t0 = 0.0
            var t1 = 1.0
            val ps = doubleArrayOf(-dx, dx, -dy, dy)
            val qs = doubleArrayOf(ax - min, max - ax, ay - min, max - ay)
            for (i in 0 until ps.size) {
                val p = ps[i]
                val q = qs[i]
                if (p == 0.0) {
                    if (q < 0.0) return null
                } else {
                    val t = q / p
                    if (p < 0.0) {
                        if (t > t1) return null
                        if (t > t0) t0 = t
                    } else {
                        if (t < t0) return null
                        if (t < t1) t1 = t
                    }
                }
            }
            return ClippedSegment(
                start = MvtPoint((ax + t0 * dx).roundToInt(), (ay + t0 * dy).roundToInt()),
                end = MvtPoint((ax + t1 * dx).roundToInt(), (ay + t1 * dy).roundToInt()),
                leaves = t1 < 1.0
            )
        }

        /** [ring] in the child's frame clipped to the square, or `null` when too little is left. */
        fun clipRing(ring: List<MvtPoint>): List<MvtPoint>? {
            var xs = DoubleArray(ring.size) { x(ring[it].x) }
            var ys = DoubleArray(ring.size) { y(ring[it].y) }
            for (edge in 0 until EDGES) {
                if (xs.isEmpty()) return null
                val outX = ArrayList<Double>(xs.size + 2)
                val outY = ArrayList<Double>(ys.size + 2)
                for (i in xs.indices) {
                    val j = (i + 1) % xs.size
                    val aIn = inside(edge, xs[i], ys[i])
                    val bIn = inside(edge, xs[j], ys[j])
                    if (aIn) {
                        outX.add(xs[i])
                        outY.add(ys[i])
                    }
                    if (aIn != bIn) {
                        val t = crossing(edge, xs[i], ys[i], xs[j], ys[j])
                        outX.add(xs[i] + t * (xs[j] - xs[i]))
                        outY.add(ys[i] + t * (ys[j] - ys[i]))
                    }
                }
                xs = outX.toDoubleArray()
                ys = outY.toDoubleArray()
            }
            val points = ArrayList<MvtPoint>(xs.size)
            for (i in xs.indices) points.addDistinct(MvtPoint(xs[i].roundToInt(), ys[i].roundToInt()))
            return MvtGeometryCodec.cleanRing(points)?.takeIf { it.size >= MIN_RING_POINTS }
        }

        private fun inside(edge: Int, x: Double, y: Double): Boolean = when (edge) {
            0 -> x >= min
            1 -> x <= max
            2 -> y >= min
            else -> y <= max
        }

        private fun crossing(edge: Int, ax: Double, ay: Double, bx: Double, by: Double): Double = when (edge) {
            0 -> (min - ax) / (bx - ax)
            1 -> (max - ax) / (bx - ax)
            2 -> (min - ay) / (by - ay)
            else -> (max - ay) / (by - ay)
        }

        private companion object {
            const val EDGES = 4
        }
    }

    /** A segment's part inside the square; [leaves] when it was cut short at its far end. */
    private class ClippedSegment(val start: MvtPoint, val end: MvtPoint, val leaves: Boolean)

    private fun MutableList<MvtPoint>.addDistinct(point: MvtPoint) {
        if (lastOrNull() != point) add(point)
    }

    private fun Double.roundToInt(): Int = roundToLong().toInt()

    private fun zigZag(value: Int): Int = (value shl 1) xor (value shr Int.SIZE_BITS - 1)
}
