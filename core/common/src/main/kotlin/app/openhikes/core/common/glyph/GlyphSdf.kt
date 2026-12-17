package app.openhikes.core.common.glyph

import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Turns a glyph's anti-aliased coverage into the signed distance field MapLibre draws its text
 * from, as MapLibre's own local glyph rasterizer and Mapbox's TinySDF do: the distance from each
 * pixel to the glyph's edge, [RADIUS] pixels across, with the edge at [EDGE_VALUE] of 255.
 *
 * The coverage is the glyph drawn at [GlyphRange.FONT_SIZE] pixels with a [GlyphRange.BUFFER]-pixel
 * margin on every side, one byte per pixel, 255 inside the letter and 0 outside.
 */
object GlyphSdf {
    /** How far, in pixels, the field reaches from the edge before it is cut off. */
    const val RADIUS = 8.0

    /** The share of the field's 255 levels given to the outside of the edge. */
    const val CUTOFF = 0.25

    /** The value the field takes on the glyph's edge, which MapLibre's text shader draws at. */
    const val EDGE_VALUE = 191

    private const val INF = 1e20
    private const val FULL = 255.0
    private const val HALF = 0.5

    fun fromCoverage(coverage: ByteArray, width: Int, height: Int): ByteArray {
        require(width >= 0 && height >= 0 && coverage.size == width * height) {
            "Coverage holds ${coverage.size} bytes for a $width×$height glyph"
        }
        val size = width * height
        val outer = DoubleArray(size)
        val inner = DoubleArray(size)
        for (i in 0 until size) {
            val alpha = (coverage[i].toInt() and 0xFF) / FULL
            when {
                alpha >= 1.0 -> {
                    outer[i] = 0.0
                    inner[i] = INF
                }
                alpha <= 0.0 -> {
                    outer[i] = INF
                    inner[i] = 0.0
                }
                else -> {
                    val toEdge = max(0.0, HALF - alpha)
                    val fromEdge = max(0.0, alpha - HALF)
                    outer[i] = toEdge * toEdge
                    inner[i] = fromEdge * fromEdge
                }
            }
        }
        val scratch = Scratch(max(width, height))
        transform(outer, width, height, scratch)
        transform(inner, width, height, scratch)
        return ByteArray(size) { i ->
            val distance = sqrt(outer[i]) - sqrt(inner[i])
            val value = (FULL - FULL * (distance / RADIUS + CUTOFF)).roundToInt().coerceIn(0, FULL.toInt())
            value.toByte()
        }
    }

    private class Scratch(length: Int) {
        val f = DoubleArray(length)
        val d = DoubleArray(length)
        val v = IntArray(length)
        val z = DoubleArray(length + 1)
    }

    /** Felzenszwalb and Huttenlocher's squared Euclidean distance transform, by columns then rows. */
    private fun transform(grid: DoubleArray, width: Int, height: Int, scratch: Scratch) {
        for (x in 0 until width) {
            for (y in 0 until height) scratch.f[y] = grid[y * width + x]
            transform1d(height, scratch)
            for (y in 0 until height) grid[y * width + x] = scratch.d[y]
        }
        for (y in 0 until height) {
            for (x in 0 until width) scratch.f[x] = grid[y * width + x]
            transform1d(width, scratch)
            for (x in 0 until width) grid[y * width + x] = scratch.d[x]
        }
    }

    private fun transform1d(n: Int, scratch: Scratch) {
        if (n == 0) return
        val f = scratch.f
        val v = scratch.v
        val z = scratch.z
        v[0] = 0
        z[0] = -INF
        z[1] = INF
        var k = 0
        for (q in 1 until n) {
            var s = intersection(f, q, v[k])
            while (s <= z[k]) {
                k--
                s = intersection(f, q, v[k])
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = INF
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) k++
            val offset = (q - v[k]).toDouble()
            scratch.d[q] = offset * offset + f[v[k]]
        }
    }

    private fun intersection(f: DoubleArray, q: Int, r: Int): Double =
        ((f[q] + q.toDouble() * q) - (f[r] + r.toDouble() * r)) / (2.0 * (q - r))
}
