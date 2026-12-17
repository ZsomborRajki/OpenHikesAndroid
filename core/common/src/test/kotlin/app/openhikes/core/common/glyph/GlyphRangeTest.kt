package app.openhikes.core.common.glyph

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GlyphRangeTest {
    @Test
    fun readsOnlyTheRangesMapLibreAsksFor() {
        assertThat(GlyphRange.parse("0-255")).isEqualTo(GlyphRange(0))
        assertThat(GlyphRange.parse("1024-1279")?.codePoints).isEqualTo(0x400..0x4FF)
        assertThat(GlyphRange.parse("65280-65535")).isEqualTo(GlyphRange(65280))
        assertThat(GlyphRange.parse("65536-65791")).isNull()
        assertThat(GlyphRange.parse("1-256")).isNull()
        assertThat(GlyphRange.parse("0-511")).isNull()
        assertThat(GlyphRange.parse("../0-255")).isNull()
        assertThat(GlyphRange.parse("")).isNull()
    }

    @Test
    fun encodesMapLibresGlyphProtobuf() {
        val ink = ByteArray((1 + 2 * GlyphRange.BUFFER) * (2 + 2 * GlyphRange.BUFFER)) { 7 }
        val glyphs = listOf(
            GlyphRange.Glyph(id = 0x416, width = 1, height = 2, left = -1, top = -9, advance = 14, bitmap = ink),
            GlyphRange.Glyph(id = 0x20, width = 0, height = 0, left = 0, top = 0, advance = 6, bitmap = ByteArray(0)),
            GlyphRange.Glyph(id = 0x401, width = 0, height = 0, left = 0, top = 0, advance = 6, bitmap = ByteArray(0))
        )

        val bytes = GlyphRange(1024).encode("OpenHikes Regular", glyphs)

        val stacks = Proto(bytes).fields()
        assertThat(stacks.map { it.first }).containsExactly(1)
        val stack = Proto(stacks.single().second as ByteArray).fields()
        assertThat(String(stack[0].second as ByteArray)).isEqualTo("OpenHikes Regular")
        assertThat(String(stack[1].second as ByteArray)).isEqualTo("1024-1279")
        // The space belongs to another range and is left out; the rest go in code point order.
        val written = stack.drop(2).map { Proto(it.second as ByteArray).fields().toMap() }
        assertThat(written.map { it[1] }).containsExactly(0x401L, 0x416L).inOrder()
        val zhe = written[1]
        assertThat((zhe[2] as ByteArray).size).isEqualTo(ink.size)
        assertThat(zhe[3]).isEqualTo(1L)
        assertThat(zhe[4]).isEqualTo(2L)
        assertThat(zhe[5]).isEqualTo(1L) // -1, zig-zag encoded
        assertThat(zhe[6]).isEqualTo(17L) // -9, zig-zag encoded
        assertThat(zhe[7]).isEqualTo(14L)
        assertThat(written[0].containsKey(2)).isFalse()
    }

    @Test
    fun measuresTheTopFromMapLibresLineTop() {
        assertThat(GlyphRange.topFromAscent(17)).isEqualTo(-10)
    }

    /** A minimal protobuf reader: varints as [Long], length-delimited fields as [ByteArray]. */
    private class Proto(private val bytes: ByteArray) {
        private var position = 0

        fun fields(): List<Pair<Int, Any>> {
            val out = ArrayList<Pair<Int, Any>>()
            while (position < bytes.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> out += field to varint()
                    2 -> {
                        val length = varint().toInt()
                        out += field to bytes.copyOfRange(position, position + length)
                        position += length
                    }
                    else -> error("Unexpected wire type")
                }
            }
            return out
        }

        private fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val byte = bytes[position++].toInt() and 0xFF
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte < 0x80) return result
                shift += 7
            }
        }
    }
}
