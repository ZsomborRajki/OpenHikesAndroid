package app.openhikes.wear.tile

import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import java.text.Normalizer

/**
 * The room a tile's text has on the screen it is drawn on: the screen's [widthDp] and the hiker's
 * [fontScale].
 *
 * The screen's shape changes nothing: Material 3's primary layout gives a round and a square screen
 * the same side margins, a share of the width, and on a round screen its main slot stays inside the
 * circle down to the edge button.
 */
internal data class TileScreen(val widthDp: Float, val fontScale: Float) {
    companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** A request that does not say its font scale (`0`) is taken at the largest. */
        fun of(device: DeviceParameters): TileScreen = TileScreen(
            widthDp = device.screenWidthDp.toFloat(),
            fontScale = device.fontScale.takeIf { it > 0f } ?: LARGEST_FONT_SCALE
        )
    }
}

/**
 * The tile's detail line: the walk's distance, then its trail's name when the whole line fits its
 * [MAX_LINES] lines with every word whole, and otherwise the distance alone, as the iOS glance shows
 * only the distance. A name cut with an ellipsis reads as broken, and ProtoLayout can neither measure
 * text nor drop an element that overflows, so the tile decides here, before it builds its layout.
 *
 * The decision rests on an estimate of the line's width, never a measure: nothing here can lay text
 * out. Each character counts as the widest of its class in Roboto Flex at Body Small's weight 500
 * and width 110, the face ProtoLayout asks for, measured once and rounded up (`f` and `i` as 0.32 em,
 * `a` and `o` as 0.61, `m` and `w` as 0.93, a capital as 0.76, a CJK character as 1.0), plus a
 * twentieth for a watch whose system font stands in for it, plus the type's tracking. A script
 * the classes do not cover counts every letter a full em, and an emoji 1.3. Lines break only at
 * spaces, as the renderer may at the least, and a word wider than a line drops the name, never
 * breaks it. Every error is toward a wider line, so a name that would have fitted is sometimes left
 * out, and a name that shows is never cut (`PhoneRecordingTileDetailFitTest` lays every line it
 * keeps out with the real line breaker, in every language and on every watch of the screenshot
 * matrix).
 */
internal object TileDetailLine {
    /** The detail text's line limit; the layout ends anything longer in an ellipsis. */
    const val MAX_LINES = 2

    /** Between the distance and the name. */
    const val SEPARATOR = " · "

    /** [detail], then [trail] after [SEPARATOR] when that whole line fits [screen]. */
    fun text(detail: String, trail: String?, screen: TileScreen): String {
        if (trail.isNullOrBlank()) return detail
        val line = detail + SEPARATOR + trail
        return if (fits(line, screen)) line else detail
    }

    /** Whether [line] wraps into [MAX_LINES] lines or fewer on [screen], every word whole on its line. */
    fun fits(line: String, screen: TileScreen): Boolean {
        val room = screen.widthDp * MAIN_SLOT_SHARE
        val space = widthDp(" ", screen)
        var lines = 1
        var used = 0f
        for (word in line.split(' ')) {
            val width = widthDp(word, screen)
            when {
                width > room -> return false
                used == 0f -> used = width
                used + space + width <= room -> used += space + width
                else -> {
                    lines += 1
                    used = width
                }
            }
        }
        return lines <= MAX_LINES
    }

    /** The estimated width of [text] in Body Small on [screen], in dp: never less than it draws. */
    fun widthDp(text: String, screen: TileScreen): Float {
        var ems = 0f
        var characters = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            ems += advanceEm(codePoint)
            characters += 1
            index += Character.charCount(codePoint)
        }
        val sizeDp = BODY_SMALL_SIZE_SP * screen.fontScale
        val trackingDp = BODY_SMALL_TRACKING_SP * screen.fontScale
        return ems * FONT_MARGIN * sizeDp + trackingDp * characters
    }

    /** The widest advance of [codePoint]'s class, in ems. */
    private fun advanceEm(codePoint: Int): Float {
        val type = Character.getType(codePoint)
        val base = baseOf(codePoint)
        return when {
            type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() -> 0f
            codePoint > Character.MAX_VALUE.code || type == Character.OTHER_SYMBOL.toInt() -> SYMBOL_EM
            FULL_WIDTH.any { codePoint in it } -> FULL_EM
            Character.UnicodeScript.of(base.code) !in MEASURED_SCRIPTS -> FULL_EM
            else -> measuredEm(base)
        }
    }

    /** The widest advance of [base]'s class among the letters, figures and marks measured. */
    private fun measuredEm(base: Char): Float = when {
        base in SLENDER -> SLENDER_EM
        base in NARROW -> NARROW_EM
        base in WIDEST -> WIDEST_EM
        base in WIDE -> WIDE_EM
        Character.isUpperCase(base) || Character.isTitleCase(base) -> CAPITAL_EM
        base in SLIM -> SLIM_EM
        base.code in 'a'.code..'z'.code || base.code in '0'.code..'9'.code -> REGULAR_EM
        else -> OTHER_EM
    }

    /** The letter an accented one is built on (`é` is `e`), or [codePoint] itself. */
    private fun baseOf(codePoint: Int): Char {
        if (codePoint > Character.MAX_VALUE.code) return Character.MAX_VALUE
        val decomposed = Normalizer.normalize(codePoint.toChar().toString(), Normalizer.Form.NFD)
        return decomposed.first()
    }

    /** Body Small: 12 sp, tracked 0.4 sp. */
    private const val BODY_SMALL_SIZE_SP = 12f
    private const val BODY_SMALL_TRACKING_SP = 0.4f

    /** The main slot's share of the width: the primary layout's side margins with a title and an edge button. */
    private const val MAIN_SLOT_SHARE = 1f - 2 * 0.071f

    /** For a system font that stands in for Roboto Flex, a little wider. */
    private const val FONT_MARGIN = 1.05f

    private const val SLENDER_EM = 0.32f
    private const val NARROW_EM = 0.36f
    private const val SLIM_EM = 0.57f
    private const val REGULAR_EM = 0.61f
    private const val OTHER_EM = 0.68f
    private const val CAPITAL_EM = 0.76f
    private const val WIDE_EM = 0.93f
    private const val FULL_EM = 1.0f
    private const val WIDEST_EM = 1.08f
    private const val SYMBOL_EM = 1.3f

    /**
     * East Asian wide characters, a full em whatever their script: Hangul Jamo, the CJK blocks with
     * their punctuation and kana (`ー` is common to Hiragana and Katakana), Hangul syllables, CJK
     * compatibility ideographs and forms, and the fullwidth forms.
     */
    private val FULL_WIDTH = listOf(
        0x1100..0x115F,
        0x2E80..0xA4CF,
        0xAC00..0xD7A3,
        0xF900..0xFAFF,
        0xFE30..0xFE4F,
        0xFF00..0xFF60,
        0xFFE0..0xFFE6
    )

    /** Scripts whose letters the classes were measured on; `COMMON` holds digits, spaces and punctuation. */
    private val MEASURED_SCRIPTS = setOf(
        Character.UnicodeScript.LATIN,
        Character.UnicodeScript.CYRILLIC,
        Character.UnicodeScript.GREEK,
        Character.UnicodeScript.COMMON,
        Character.UnicodeScript.INHERITED
    )

    private const val SLENDER = " \u00A0\u202F\u2009\u200A'’‘,.:;!|/\\·fijlłıIіїІЇ"
    private const val NARROW = "rt()-[]{}"
    private const val SLIM = "ceksvxyz"
    private const val WIDE = "mwMWæ#…—жмшщыюфМЪФЫΜφψωΨΩΦ"
    private const val WIDEST = "@%œŒÆЖШЩЮ"
}
