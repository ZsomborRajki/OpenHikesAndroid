package app.openhikes.core.common.vectortile

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-JVM 2D polygon boolean difference (`subjects \ clips`) in MVT grid space so intermittent
 * water polygons punch cleanly out of basemap water polygons without leaving shoreline slivers or
 * touching unaffected areas.
 */
object PolygonDifference {
    private const val DEFAULT_EDGE_TOLERANCE = 16.0
    private const val MIN_MVT_TWICE_AREA = 8L
    private const val MIN_RING_VERTICES = 3

    fun subtract(
        subjects: List<MvtPolygon>,
        clips: List<MvtPolygon>,
        edgeTolerance: Double = DEFAULT_EDGE_TOLERANCE,
        budget: VectorTileWorkBudget = VectorTileWorkBudget.unlimited()
    ): List<MvtPolygon> {
        val clipPolys = clips.mapNotNull(::toDoublePolygon)
        if (subjects.isEmpty() || clipPolys.isEmpty()) return subjects

        val result = ArrayList<MvtPolygon>(subjects.size)
        for (subject in subjects) {
            subtractSubject(subject, clipPolys, edgeTolerance, budget, result)
        }
        return result
    }

    private fun subtractSubject(
        subject: MvtPolygon,
        clipPolys: List<DPoly>,
        edgeTolerance: Double,
        budget: VectorTileWorkBudget,
        out: MutableList<MvtPolygon>
    ) {
        val dSubject = toDoublePolygon(subject) ?: return
        val overlapping = clipPolys.filter { PolygonBooleanCore.bboxOverlaps(dSubject.bbox, it.bbox, edgeTolerance) }
        if (overlapping.isEmpty()) {
            out.add(subject)
        } else if (!PolygonCoverDetector.isWhollyCovered(dSubject, overlapping, edgeTolerance, budget)) {
            subtractOverlapping(dSubject, overlapping, budget).mapNotNullTo(out, ::toMvtPolygon)
        }
    }

    private fun subtractOverlapping(
        dSubject: DPoly,
        overlapping: List<DPoly>,
        budget: VectorTileWorkBudget
    ): List<DPoly> {
        var remaining = listOf(dSubject)
        for (clip in overlapping) {
            remaining = remaining.flatMap { current ->
                if (PolygonBooleanCore.bboxOverlaps(current.bbox, clip.bbox, 0.0)) {
                    PolygonBooleanCore.subtractSingle(current, clip, budget)
                } else {
                    listOf(current)
                }
            }
            if (remaining.isEmpty()) break
        }
        return remaining
    }

    private fun toDoublePolygon(polygon: MvtPolygon): DPoly? {
        val outer = normalizeRing(polygon.outer.map { DPt(it.x.toDouble(), it.y.toDouble()) }, positive = true)
            ?: return null
        val holes = polygon.holes.mapNotNull { hole ->
            normalizeRing(hole.map { DPt(it.x.toDouble(), it.y.toDouble()) }, positive = false)
        }
        return DPoly(outer, holes, PolygonBooleanCore.ringBbox(outer))
    }

    private fun toMvtPolygon(polygon: DPoly): MvtPolygon? {
        val outer = roundRing(polygon.outer)
            ?.takeIf { abs(MvtGeometryCodec.twiceSignedArea(it)) >= MIN_MVT_TWICE_AREA }
            ?: return null
        val holes = polygon.holes.mapNotNull { hole ->
            roundRing(hole)?.takeIf { abs(MvtGeometryCodec.twiceSignedArea(it)) >= MIN_MVT_TWICE_AREA }
        }
        return MvtPolygon(outer, holes)
    }

    private fun roundRing(ring: List<DPt>): List<MvtPoint>? {
        val out = ArrayList<MvtPoint>(ring.size)
        for (pt in ring) {
            val mvt = MvtPoint(pt.x.roundToInt(), pt.y.roundToInt())
            if (out.isEmpty() || out.last() != mvt) out.add(mvt)
        }
        if (out.size >= 2 && out.first() == out.last()) out.removeAt(out.lastIndex)
        return out.takeIf { it.size >= MIN_RING_VERTICES }
    }

    private fun normalizeRing(points: List<DPt>, positive: Boolean): List<DPt>? {
        val area = if (points.size >= MIN_RING_VERTICES) PolygonBooleanCore.twiceArea(points) else 0.0
        return when {
            abs(area) < PolygonBooleanCore.MIN_TWICE_AREA -> null
            (area > 0.0) == positive -> points
            else -> points.asReversed()
        }
    }
}

private object PolygonCoverDetector {
    private const val COVER_SAMPLE_STEP = 64.0
    private const val HALF = 0.5

    fun isWhollyCovered(
        subject: DPoly,
        clips: List<DPoly>,
        edgeTolerance: Double,
        budget: VectorTileWorkBudget
    ): Boolean {
        val ring = subject.outer
        val stepsPerPoint = clips.sumOf { it.vertexCount }.toLong()
        var allBoundaryCovered = true
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val steps = max(1, ceil(hypot(b.x - a.x, b.y - a.y) / COVER_SAMPLE_STEP).toInt())
            for (s in 0 until steps) {
                val t = s.toDouble() / steps.toDouble()
                val pt = DPt(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
                budget.spend(stepsPerPoint)
                if (!isPointCovered(pt, clips, edgeTolerance)) {
                    allBoundaryCovered = false
                    break
                }
            }
            if (!allBoundaryCovered) break
        }
        val interior = if (allBoundaryCovered) findInteriorPoint(subject) else null
        return allBoundaryCovered && (interior == null || isPointCovered(interior, clips, edgeTolerance))
    }

    private fun isPointCovered(pt: DPt, clips: List<DPoly>, edgeTolerance: Double): Boolean = clips.any { clip ->
        clip.bbox.contains(pt, edgeTolerance) &&
            (PolygonBooleanCore.pointInPolygon(pt, clip) || minDistanceToPolygon(pt, clip) <= edgeTolerance)
    }

    private fun minDistanceToPolygon(pt: DPt, poly: DPoly): Double {
        var best = minDistanceToRing(pt, poly.outer)
        for (hole in poly.holes) {
            best = minOf(best, minDistanceToRing(pt, hole))
        }
        return best
    }

    private fun minDistanceToRing(pt: DPt, ring: List<DPt>): Double {
        var best = Double.POSITIVE_INFINITY
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val dx = b.x - a.x
            val dy = b.y - a.y
            val lenSq = dx * dx + dy * dy
            val t = (if (lenSq > 0.0) ((pt.x - a.x) * dx + (pt.y - a.y) * dy) / lenSq else 0.0).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(pt.x - (a.x + t * dx), pt.y - (a.y + t * dy)))
        }
        return best
    }

    private fun findInteriorPoint(poly: DPoly): DPt? {
        val midY = (poly.bbox.minY + poly.bbox.maxY) * HALF
        val xs = ArrayList<Double>()
        PolygonBooleanCore.collectScanlineXs(poly.outer, midY, xs)
        poly.holes.forEach { PolygonBooleanCore.collectScanlineXs(it, midY, xs) }
        xs.sort()
        return if (xs.size >= 2) DPt((xs[0] + xs[1]) * HALF, midY) else null
    }
}

internal data class DPt(val x: Double, val y: Double)

internal data class Bbox(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    fun contains(pt: DPt, pad: Double): Boolean =
        pt.x >= minX - pad && pt.x <= maxX + pad && pt.y >= minY - pad && pt.y <= maxY + pad
}

internal data class DPoly(val outer: List<DPt>, val holes: List<List<DPt>>, val bbox: Bbox) {
    val vertexCount: Int get() = outer.size + holes.sumOf { it.size }
}

internal data class PolySeg(val a: DPt, val b: DPt) {
    val midpoint: DPt get() = DPt((a.x + b.x) * HALF, (a.y + b.y) * HALF)

    fun at(t: Double): DPt = when {
        t <= 0.0 -> a
        t >= 1.0 -> b
        else -> DPt(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
    }

    fun dot(other: PolySeg): Double = (b.x - a.x) * (other.b.x - other.a.x) + (b.y - a.y) * (other.b.y - other.a.y)

    fun overlapsBbox(other: PolySeg, eps: Double): Boolean {
        val xOverlaps = max(a.x, b.x) >= min(other.a.x, other.b.x) - eps &&
            min(a.x, b.x) <= max(other.a.x, other.b.x) + eps
        val yOverlaps = max(a.y, b.y) >= min(other.a.y, other.b.y) - eps &&
            min(a.y, b.y) <= max(other.a.y, other.b.y) + eps
        return xOverlaps && yOverlaps
    }

    private companion object {
        const val HALF = 0.5
    }
}

internal object PolygonBooleanCore {
    const val MIN_TWICE_AREA = 1e-4
    const val EPS = 1e-7
    private const val MIN_RING_VERTICES = 3
    private const val SNAP_SCALE = 10_000.0
    private const val LOW_INT32_MASK = 0xFFFF_FFFFL

    fun subtractSingle(subject: DPoly, clip: DPoly, budget: VectorTileWorkBudget): List<DPoly> {
        val subjRaw = SegmentSubdivider.extractEdges(subject)
        val clipRaw = SegmentSubdivider.extractEdges(clip)
        // Each side's edges are cut at every edge of the other.
        budget.spend(2L * subjRaw.size * clipRaw.size)
        val subjPieces = SegmentSubdivider.subdivideAll(subjRaw, clipRaw)
        val clipPieces = SegmentSubdivider.subdivideAll(clipRaw, subjRaw)
        // Each piece's midpoint is tested against the other side's rings.
        budget.spend(subjPieces.size.toLong() * clip.vertexCount + clipPieces.size.toLong() * subject.vertexCount)

        val clipLookup = clipPieces.associateBy { UndirectedKey.of(it.a, it.b) }
        val kept = ArrayList<PolySeg>(subjPieces.size + clipPieces.size)
        val consumedShared = HashSet<UndirectedKey>()

        for (seg in subjPieces) {
            val key = UndirectedKey.of(seg.a, seg.b)
            val shared = clipLookup[key]
            if (shared != null) {
                consumedShared.add(key)
                if (seg.dot(shared) < 0.0) kept.add(seg)
            } else if (!pointInPolygon(seg.midpoint, clip)) {
                kept.add(seg)
            }
        }
        for (seg in clipPieces) {
            val isUnsharedInsideSubject = UndirectedKey.of(seg.a, seg.b) !in consumedShared &&
                pointInPolygon(seg.midpoint, subject)
            if (isUnsharedInsideSubject) kept.add(PolySeg(seg.b, seg.a))
        }
        return PolygonRingAssembler.assemble(kept)
    }

    fun bboxOverlaps(a: Bbox, b: Bbox, pad: Double): Boolean =
        a.maxX >= b.minX - pad && a.minX <= b.maxX + pad && a.maxY >= b.minY - pad && a.minY <= b.maxY + pad

    fun pointInPolygon(pt: DPt, poly: DPoly): Boolean {
        if (!poly.bbox.contains(pt, EPS)) return false
        return pointInRing(pt, poly.outer) && poly.holes.none { pointInRing(pt, it) }
    }

    fun pointInRing(pt: DPt, ring: List<DPt>): Boolean {
        var inside = false
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val crosses = (a.y > pt.y) != (b.y > pt.y)
            if (crosses) {
                val hitX = (b.x - a.x) * (pt.y - a.y) / (b.y - a.y) + a.x
                if (pt.x < hitX) inside = !inside
            }
        }
        return inside
    }

    fun twiceArea(ring: List<DPt>): Double {
        if (ring.size < MIN_RING_VERTICES) return 0.0
        var sum = 0.0
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            sum += a.x * b.y - b.x * a.y
        }
        return sum
    }

    fun ringBbox(ring: List<DPt>): Bbox = Bbox(
        minX = ring.minOf { it.x },
        minY = ring.minOf { it.y },
        maxX = ring.maxOf { it.x },
        maxY = ring.maxOf { it.y }
    )

    fun collectScanlineXs(ring: List<DPt>, y: Double, into: MutableList<Double>) {
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            val aBelow = a.y <= y && b.y > y
            val bBelow = b.y <= y && a.y > y
            if (aBelow || bBelow) {
                into.add(a.x + (y - a.y) * (b.x - a.x) / (b.y - a.y))
            }
        }
    }

    fun snapPointKey(pt: DPt): Long = ((pt.x * SNAP_SCALE).roundToLong() shl Int.SIZE_BITS) or
        ((pt.y * SNAP_SCALE).roundToLong() and LOW_INT32_MASK)

    private data class UndirectedKey(val p1: Long, val p2: Long) {
        companion object {
            fun of(a: DPt, b: DPt): UndirectedKey {
                val ka = snapPointKey(a)
                val kb = snapPointKey(b)
                return if (ka <= kb) UndirectedKey(ka, kb) else UndirectedKey(kb, ka)
            }
        }
    }
}

private object SegmentSubdivider {
    fun extractEdges(poly: DPoly): List<PolySeg> {
        val out = ArrayList<PolySeg>()
        appendRingEdges(poly.outer, out)
        poly.holes.forEach { appendRingEdges(it, out) }
        return out
    }

    private fun appendRingEdges(ring: List<DPt>, out: MutableList<PolySeg>) {
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            if (hypot(b.x - a.x, b.y - a.y) > PolygonBooleanCore.EPS) out.add(PolySeg(a, b))
        }
    }

    fun subdivideAll(edges: List<PolySeg>, against: List<PolySeg>): List<PolySeg> {
        val result = ArrayList<PolySeg>(edges.size)
        val params = ArrayList<Double>()
        for (seg in edges) {
            params.clear()
            params.add(0.0)
            params.add(1.0)
            for (other in against) {
                if (seg.overlapsBbox(other, PolygonBooleanCore.EPS)) collectSplitParams(seg, other, params)
            }
            params.sort()
            var prevT = 0.0
            for (t in params) {
                if (t - prevT > PolygonBooleanCore.EPS) {
                    val a = seg.at(prevT)
                    val b = seg.at(t)
                    if (hypot(b.x - a.x, b.y - a.y) > PolygonBooleanCore.EPS) result.add(PolySeg(a, b))
                    prevT = t
                }
            }
        }
        return result
    }

    private fun collectSplitParams(seg: PolySeg, other: PolySeg, params: MutableList<Double>) {
        val dx1 = seg.b.x - seg.a.x
        val dy1 = seg.b.y - seg.a.y
        val dx2 = other.b.x - other.a.x
        val dy2 = other.b.y - other.a.y
        val denom = dx1 * dy2 - dy1 * dx2
        val rx = other.a.x - seg.a.x
        val ry = other.a.y - seg.a.y

        if (abs(denom) <= PolygonBooleanCore.EPS * (hypot(dx1, dy1) + hypot(dx2, dy2))) {
            val len1Sq = dx1 * dx1 + dy1 * dy1
            if (len1Sq <= PolygonBooleanCore.EPS ||
                abs(rx * dy1 - ry * dx1) > PolygonBooleanCore.EPS * hypot(dx1, dy1)
            ) {
                return
            }
            val tA = ((other.a.x - seg.a.x) * dx1 + (other.a.y - seg.a.y) * dy1) / len1Sq
            val tB = ((other.b.x - seg.a.x) * dx1 + (other.b.y - seg.a.y) * dy1) / len1Sq
            if (isInteriorParam(tA)) params.add(tA)
            if (isInteriorParam(tB)) params.add(tB)
            return
        }
        val t = (rx * dy2 - ry * dx2) / denom
        val u = (rx * dy1 - ry * dx1) / denom
        if (isInteriorParam(t) && isClosedUnitParam(u)) params.add(t)
    }

    private fun isInteriorParam(t: Double): Boolean = t > PolygonBooleanCore.EPS && t < 1.0 - PolygonBooleanCore.EPS

    private fun isClosedUnitParam(u: Double): Boolean =
        u >= -PolygonBooleanCore.EPS && u <= 1.0 + PolygonBooleanCore.EPS
}

private object PolygonRingAssembler {
    private const val MIN_RING_VERTICES = 3
    private const val HALF = 0.5
    private const val FULL_TURN = Math.PI * 2.0

    fun assemble(edges: List<PolySeg>): List<DPoly> {
        if (edges.isEmpty()) return emptyList()
        val outgoing = HashMap<Long, MutableList<Int>>()
        edges.forEachIndexed { idx, seg ->
            outgoing.getOrPut(PolygonBooleanCore.snapPointKey(seg.a)) { ArrayList(2) }.add(idx)
        }
        val used = BooleanArray(edges.size)
        val outers = ArrayList<Pair<List<DPt>, Bbox>>()
        val holes = ArrayList<List<DPt>>()

        for (startIdx in edges.indices) {
            if (!used[startIdx]) {
                val ring = traceRing(startIdx, edges, outgoing, used) ?: continue
                val area = PolygonBooleanCore.twiceArea(ring)
                if (area > PolygonBooleanCore.MIN_TWICE_AREA) {
                    outers.add(ring to PolygonBooleanCore.ringBbox(ring))
                } else if (area < -PolygonBooleanCore.MIN_TWICE_AREA) {
                    holes.add(ring)
                }
            }
        }
        return attachHolesToOuters(outers, holes)
    }

    private fun traceRing(
        startIdx: Int,
        edges: List<PolySeg>,
        outgoing: Map<Long, List<Int>>,
        used: BooleanArray
    ): List<DPt>? {
        val ring = ArrayList<DPt>()
        var currentIdx = startIdx
        val startKey = PolygonBooleanCore.snapPointKey(edges[startIdx].a)
        while (currentIdx >= 0 && !used[currentIdx]) {
            used[currentIdx] = true
            val seg = edges[currentIdx]
            ring.add(seg.a)
            val endKey = PolygonBooleanCore.snapPointKey(seg.b)
            if (endKey == startKey) return simplifyRing(ring)
            val candidates = outgoing[endKey]?.filter { !used[it] }.orEmpty()
            currentIdx = pickNextEdge(seg, candidates, edges)
        }
        return null
    }

    private fun pickNextEdge(incoming: PolySeg, candidates: List<Int>, edges: List<PolySeg>): Int {
        if (candidates.size <= 1) return candidates.firstOrNull() ?: -1
        val backAngle = atan2(incoming.a.y - incoming.b.y, incoming.a.x - incoming.b.x)
        var bestIdx = candidates[0]
        var bestTurn = Double.POSITIVE_INFINITY
        for (idx in candidates) {
            val next = edges[idx]
            val fwdAngle = atan2(next.b.y - next.a.y, next.b.x - next.a.x)
            var turn = fwdAngle - backAngle
            while (turn <= 0.0) turn += FULL_TURN
            if (turn < bestTurn) {
                bestTurn = turn
                bestIdx = idx
            }
        }
        return bestIdx
    }

    private fun simplifyRing(points: List<DPt>): List<DPt>? {
        if (points.size < MIN_RING_VERTICES) return null
        val cleaned = ArrayList<DPt>(points.size)
        for (i in points.indices) {
            val prev = points[(i - 1 + points.size) % points.size]
            val curr = points[i]
            val next = points[(i + 1) % points.size]
            val cross = (curr.x - prev.x) * (next.y - curr.y) - (curr.y - prev.y) * (next.x - curr.x)
            val scale = hypot(curr.x - prev.x, curr.y - prev.y) * hypot(next.x - curr.x, next.y - curr.y)
            if (scale > PolygonBooleanCore.EPS && abs(cross) > PolygonBooleanCore.EPS * scale) {
                cleaned.add(curr)
            }
        }
        return cleaned.takeIf { it.size >= MIN_RING_VERTICES }
    }

    private fun attachHolesToOuters(outers: List<Pair<List<DPt>, Bbox>>, holes: List<List<DPt>>): List<DPoly> {
        val holesByOuter = Array(outers.size) { ArrayList<List<DPt>>() }
        val outerAreas = outers.map { PolygonBooleanCore.twiceArea(it.first) }
        for (hole in holes) {
            val probe = holeProbePoint(hole)
            var bestOuter = -1
            var bestArea = Double.POSITIVE_INFINITY
            for (i in outers.indices) {
                val (outerRing, bbox) = outers[i]
                val eligible = bbox.contains(probe, PolygonBooleanCore.EPS) &&
                    outerAreas[i] < bestArea &&
                    PolygonBooleanCore.pointInRing(probe, outerRing)
                if (eligible) {
                    bestArea = outerAreas[i]
                    bestOuter = i
                }
            }
            if (bestOuter >= 0) holesByOuter[bestOuter].add(hole)
        }
        return outers.mapIndexed { idx, (outer, bbox) -> DPoly(outer, holesByOuter[idx], bbox) }
    }

    private fun holeProbePoint(hole: List<DPt>): DPt {
        val midY = (hole.minOf { it.y } + hole.maxOf { it.y }) * HALF
        val xs = ArrayList<Double>()
        PolygonBooleanCore.collectScanlineXs(hole, midY, xs)
        xs.sort()
        return if (xs.size >= 2) DPt((xs[0] + xs[1]) * HALF, midY) else hole.first()
    }
}
