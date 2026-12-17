package app.openhikes.core.common.glyph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GlyphSdfTest {
    private fun value(field: ByteArray, width: Int, x: Int, y: Int): Int = field[y * width + x].toInt() and 0xFF

    @Test
    fun putsTheEdgeAtMapLibresEdgeValueAndFallsAwayOutside() {
        // A 20-pixel-wide square of ink, with a half-covered column on its right edge.
        val width = 40
        val height = 40
        val coverage = ByteArray(width * height)
        for (y in 10 until 30) {
            for (x in 10 until 30) coverage[y * width + x] = 0xFF.toByte()
            coverage[y * width + 30] = 0x80.toByte()
        }

        val field = GlyphSdf.fromCoverage(coverage, width, height)

        assertThat(value(field, width, 30, 20)).isWithin(2).of(GlyphSdf.EDGE_VALUE)
        assertThat(value(field, width, 20, 20)).isEqualTo(255)
        assertThat(value(field, width, 32, 20)).isLessThan(GlyphSdf.EDGE_VALUE)
        assertThat(value(field, width, 33, 20)).isLessThan(value(field, width, 32, 20))
        assertThat(value(field, width, 0, 0)).isEqualTo(0)
    }

    @Test
    fun aBlankGlyphIsAllOutside() {
        val field = GlyphSdf.fromCoverage(ByteArray(36), 6, 6)

        assertThat(field.map { it.toInt() and 0xFF }.toSet()).containsExactly(0)
    }
}
