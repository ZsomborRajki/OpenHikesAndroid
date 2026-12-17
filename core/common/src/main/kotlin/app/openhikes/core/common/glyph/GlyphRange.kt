package app.openhikes.core.common.glyph

import java.io.ByteArrayOutputStream

/**
 * One block of 256 code points MapLibre asks for its text in, such as `0-255` for Basic Latin and
 * Latin-1 or `1024-1279` for Cyrillic, and the glyphs that answer it, encoded as MapLibre's glyph
 * protobuf (`glyphs.proto`: a `glyphs` message holding one `fontstack`).
 *
 * MapLibre lays glyphs out at [FONT_SIZE] pixels with a [BUFFER]-pixel margin round each bitmap.
 */
data class GlyphRange(val start: Int) {
    val end: Int get() = start + SIZE - 1

    val codePoints: IntRange get() = start..end

    /** The range as MapLibre writes it in a glyph URL. */
    val label: String get() = "$start-$end"

    /**
     * A glyph at [FONT_SIZE] pixels. [bitmap] is its signed distance field ([GlyphSdf]), of
     * `(width + 2 * BUFFER) × (height + 2 * BUFFER)` bytes, or empty for a glyph with no ink such as
     * a space. [left] is how far the ink starts right of the pen, [top] where it starts measured as
     * MapLibre measures it ([topFromAscent]), and [advance] how far the pen moves on.
     */
    class Glyph(
        val id: Int,
        val width: Int,
        val height: Int,
        val left: Int,
        val top: Int,
        val advance: Int,
        val bitmap: ByteArray
    ) {
        init {
            val expected = if (width == 0 || height == 0) 0 else (width + 2 * BUFFER) * (height + 2 * BUFFER)
            require(bitmap.size == expected) { "Glyph $id carries ${bitmap.size} bytes, expected $expected" }
        }
    }

    /** The glyph protobuf answering this range for [fontStack]. */
    fun encode(fontStack: String, glyphs: List<Glyph>): ByteArray {
        val stack = ByteArrayOutputStream()
        GlyphProto.writeString(stack, FIELD_STACK_NAME, fontStack)
        GlyphProto.writeString(stack, FIELD_STACK_RANGE, label)
        for (glyph in glyphs.filter { it.id in codePoints }.sortedBy { it.id }) {
            GlyphProto.writeBytes(stack, FIELD_STACK_GLYPHS, encodeGlyph(glyph))
        }
        val out = ByteArrayOutputStream()
        GlyphProto.writeBytes(out, FIELD_GLYPHS_STACKS, stack.toByteArray())
        return out.toByteArray()
    }

    private fun encodeGlyph(glyph: Glyph): ByteArray {
        val out = ByteArrayOutputStream()
        GlyphProto.writeUInt(out, FIELD_GLYPH_ID, glyph.id.toLong())
        if (glyph.bitmap.isNotEmpty()) GlyphProto.writeBytes(out, FIELD_GLYPH_BITMAP, glyph.bitmap)
        GlyphProto.writeUInt(out, FIELD_GLYPH_WIDTH, glyph.width.toLong())
        GlyphProto.writeUInt(out, FIELD_GLYPH_HEIGHT, glyph.height.toLong())
        GlyphProto.writeSInt(out, FIELD_GLYPH_LEFT, glyph.left)
        GlyphProto.writeSInt(out, FIELD_GLYPH_TOP, glyph.top)
        GlyphProto.writeUInt(out, FIELD_GLYPH_ADVANCE, glyph.advance.coerceAtLeast(0).toLong())
        return out.toByteArray()
    }

    companion object {
        const val SIZE = 256

        /** The highest code point MapLibre asks glyphs for: its glyph IDs are 16 bits. */
        const val MAX_CODE_POINT = 0xFFFF

        /** The size MapLibre's glyphs are drawn at, in pixels: its one em. */
        const val FONT_SIZE = 24

        /** The margin round every glyph bitmap, in pixels. */
        const val BUFFER = 3

        /**
         * How far below the top of MapLibre's line box the baseline lies, in pixels. MapLibre
         * measures a glyph's [Glyph.top] from there, as Mapbox's own glyph server and MapLibre GL
         * JS's local glyphs (`topAdjustment`) do.
         */
        const val BASELINE_FROM_LINE_TOP = 27

        private const val FIELD_GLYPHS_STACKS = 1
        private const val FIELD_STACK_NAME = 1
        private const val FIELD_STACK_RANGE = 2
        private const val FIELD_STACK_GLYPHS = 3
        private const val FIELD_GLYPH_ID = 1
        private const val FIELD_GLYPH_BITMAP = 2
        private const val FIELD_GLYPH_WIDTH = 3
        private const val FIELD_GLYPH_HEIGHT = 4
        private const val FIELD_GLYPH_LEFT = 5
        private const val FIELD_GLYPH_TOP = 6
        private const val FIELD_GLYPH_ADVANCE = 7

        /** The range a glyph URL's `start-end` names, or `null` for anything MapLibre never asks. */
        fun parse(label: String): GlyphRange? {
            val parts = label.split('-')
            val start = parts.getOrNull(0)?.toIntOrNull()
            val end = parts.getOrNull(1)?.toIntOrNull()
            val valid = parts.size == 2 &&
                start != null &&
                end != null &&
                start >= 0 &&
                start % SIZE == 0 &&
                end == start + SIZE - 1 &&
                end <= MAX_CODE_POINT
            return if (valid) GlyphRange(start) else null
        }

        /** A glyph's [Glyph.top] from how far its ink rises above the baseline, in pixels. */
        fun topFromAscent(ascent: Int): Int = ascent - BASELINE_FROM_LINE_TOP
    }
}

private object GlyphProto {
    private const val WIRE_VARINT = 0
    private const val WIRE_LENGTH_DELIMITED = 2
    private const val FIELD_SHIFT = 3
    private const val PAYLOAD_MASK = 0x7FL
    private const val CONTINUATION = 0x80
    private const val STEP = 7

    fun writeUInt(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, (field.toLong() shl FIELD_SHIFT) or WIRE_VARINT.toLong())
        writeVarint(out, value)
    }

    fun writeSInt(out: ByteArrayOutputStream, field: Int, value: Int) {
        writeUInt(out, field, ((value shl 1) xor (value shr Int.SIZE_BITS - 1)).toUInt().toLong())
    }

    fun writeString(out: ByteArrayOutputStream, field: Int, value: String) {
        writeBytes(out, field, value.encodeToByteArray())
    }

    fun writeBytes(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeVarint(out, (field.toLong() shl FIELD_SHIFT) or WIRE_LENGTH_DELIMITED.toLong())
        writeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var remaining = value
        while (true) {
            val low = (remaining and PAYLOAD_MASK).toInt()
            remaining = remaining ushr STEP
            if (remaining == 0L) {
                out.write(low)
                return
            }
            out.write(low or CONTINUATION)
        }
    }
}
