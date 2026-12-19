package app.openhikes.wear.tile

import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import java.text.Normalizer
import kotlin.math.ceil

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
 * **The face is unknown.** The tile asks for Body Small and names no font family, so the renderer
 * draws it in the watch's own font: from API 36 the system font, asked for at width 86 where that
 * font has a width axis, and on API 35 the default sans-serif at weight 500 (protolayout-material3
 * and protolayout-renderer 1.4.2). The watch's maker picks that font, and some watches let the
 * hiker pick another. So the width is an estimate with a margin, never a measure, and the margin
 * is a range of faces rather than one:
 * - Each character counts as the widest it draws among six sans-serif faces, rounded up to its
 *   class: Roboto (the default sans-serif on API 35 and the family Roboto Flex comes from), Rubik
 *   (a wide geometric face) and Lato (a humanist face with wide capitals), each at weight 500 and
 *   at the weight bold text gives it. Rubik in bold sets the test's Latin names up to 15% wider
 *   than Roboto at 500, and stands in for a watch maker's own face, wider than Roboto, with bold
 *   text on. `TileDetailLineWidthTest` measures every character the classes name in all six, so
 *   the next outlier fails it.
 * - Rounding each character up to its class leaves more: the estimate is 9 to 27% wider than
 *   Roboto at 500 draws the test's trail names, and still 4 to 28% wider than Rubik in bold.
 * - A character the classes do not name (a script they were not measured on, most symbols, a
 *   control character) counts as infinitely wide, so a name that holds one is left out.
 * - A face wider than all that, such as a hand-lettered font a hiker picks, can still cut a name.
 *   The estimate accepts that, as nothing tells a tile which face it is drawn in.
 *
 * Lines break only at spaces, as the renderer may at the least, and a word wider than a line drops
 * the name, never breaks it. Every error is toward a wider line, so a name that would have fitted is
 * sometimes left out (`5.2 km · Kienbergklamm and Ristfeuchthorn huts` fits two lines of a small
 * watch in all six faces, and the estimate leaves its name out), and a name that shows is never cut
 * in those faces: `PhoneRecordingTileDetailFitTest` lays every line it keeps out in each of them
 * with the platform's line breaker, in every language and on every watch of the screenshot matrix.
 *
 * The name shows as one run of words ([shownName]): a line break inside it would spend one of the
 * tile's two lines, so it is a space here.
 */
internal object TileDetailLine {
    /** The detail text's line limit; the layout ends anything longer in an ellipsis. */
    const val MAX_LINES = 2

    /** Between the distance and the name. */
    const val SEPARATOR = " · "

    /**
     * Body Small, 12 sp tracked 0.4 sp, and the primary layout's main-slot side margin, 7.1% of the
     * width with a title and an edge button: copies of protolayout-material3 1.4.2's tokens (the
     * same before API 36 and after), which `PhoneRecordingTileLayoutTest` reads back from the layout
     * the tile builds.
     */
    const val BODY_SMALL_SIZE_SP = 12f
    const val BODY_SMALL_TRACKING_SP = 0.4f
    const val MAIN_SLOT_SIDE_MARGIN = 0.071f

    /** [detail], then [trail] as [shownName] gives it after [SEPARATOR], when that whole line fits [screen]. */
    fun text(detail: String, trail: String?, screen: TileScreen): String {
        val name = trail?.let(::shownName)
        if (name.isNullOrEmpty()) return detail
        val line = detail + SEPARATOR + name
        return if (fits(line, screen)) line else detail
    }

    /**
     * [trail] as the tile shows it: composed (`o` and a combining diaeresis as `ö`), each run of line
     * breaks, tabs, other spaces and control characters as one space, without the invisible
     * characters that offer the line breaker a break or a hyphen (a soft hyphen, a zero-width space,
     * a word joiner, a byte-order mark), and trimmed. A no-break space stays: it breaks nowhere.
     */
    fun shownName(trail: String): String {
        val composed = Normalizer.normalize(trail, Normalizer.Form.NFC)
        return buildString(composed.length) {
            var pendingSpace = false
            for (char in composed) {
                when {
                    char in INVISIBLE_BREAKS -> Unit
                    // Java's whitespace, unlike Kotlin's, leaves out the no-break spaces.
                    Character.isWhitespace(char) || char.isISOControl() -> pendingSpace = isNotEmpty()
                    else -> {
                        if (pendingSpace) append(' ')
                        pendingSpace = false
                        append(char)
                    }
                }
            }
        }
    }

    /** The width of the main slot, where the detail line wraps, in dp: each side margin is rounded up to a whole dp. */
    fun roomDp(screen: TileScreen): Float = screen.widthDp - 2 * ceil(screen.widthDp * MAIN_SLOT_SIDE_MARGIN)

    /** Whether [line] wraps into [MAX_LINES] lines or fewer on [screen], every word whole on its line. */
    fun fits(line: String, screen: TileScreen): Boolean {
        val room = roomDp(screen)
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

    /**
     * The estimated width of [text] in Body Small on [screen], in dp: never less than it draws in the
     * six faces, and infinite when [text] holds a character the classes do not name.
     */
    fun widthDp(text: String, screen: TileScreen): Float {
        var ems = 0f
        var characters = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            ems += advanceEm(codePoint) ?: return Float.POSITIVE_INFINITY
            characters += 1
            index += Character.charCount(codePoint)
        }
        val sizeDp = BODY_SMALL_SIZE_SP * screen.fontScale
        val trackingDp = BODY_SMALL_TRACKING_SP * screen.fontScale
        return ems * sizeDp + trackingDp * characters
    }

    /**
     * The advance of [codePoint]'s class in ems: for a combining mark, the most it adds to the letter
     * before it, for a joiner or a variation selector nothing, and `null` for a character the classes
     * do not name.
     */
    fun advanceEm(codePoint: Int): Float? = when {
        codePoint in JOINERS -> 0f
        codePoint in SPACING_MARKS -> null
        codePoint in COMBINING_MARKS -> MARK_EM
        FULL_WIDTH.any { codePoint in it } -> FULL_EM
        PICTOGRAPHS.any { codePoint in it } -> PICTOGRAPH_EM
        codePoint > Character.MAX_VALUE.code -> null
        else -> baseOf(codePoint.toChar())?.let(CLASS_EMS::get)
    }

    /**
     * The character [char] is built on (`é` on `e`, `Ї` on `І`) when everything else in it is a
     * combining mark, or `null`. The classes hold the widest of each base's family.
     */
    private fun baseOf(char: Char): Char? {
        val decomposed = Normalizer.normalize(char.toString(), Normalizer.Form.NFD)
        return decomposed.first().takeIf { decomposed.drop(1).all { mark -> mark.code in COMBINING_MARKS } }
    }

    /**
     * The Latin letters of the shipped languages and their neighbors, Cyrillic with Ukrainian,
     * Belarusian, Serbian and Macedonian, Greek, figures, spaces and common punctuation, each in the
     * narrowest of these widths, in ems, that holds it in all six faces with a hundredth to spare.
     */
    private val CLASSES: List<Pair<Float, String>> = listOf(
        0.26f to " '\u00A0\u202F",
        0.31f to "!,.:;|¡ıі‘’",
        0.36f to "·łιІј‹›",
        0.42f to "()I[]jlΙ",
        0.47f to "\"fir{}°г‐‑",
        0.52f to "*-tζґ“”„",
        0.57f to "/\\szΓγλνξςτυχзтѕ",
        0.62f to "17<=>?L^acekvxy±¿×ð÷ŁΖΣαβδεηθκορГавексухчьэяєҐ",
        0.67f to "+2569EFTZbdghnopqu«»ßøþđħŋΒΕΞΤμσБЕТУЬбдилнопрцђџ–",
        0.72f to "#\$0348BCJKPRSVXY~¥ÞΑΚΛΡΧπЄЅЈВЗКРСХЧЭЯъћ",
        0.78f to "&ADGHN_£ÐĐŊΔΝΠΥЏАЛНПм™",
        0.84f to "%Q©®ØĦΗΘΟΩφψωЂЋДИОЦЪф—…€",
        0.90f to "OUwΦΨшыюљњ",
        0.98f to "@MmæœΜМФЫжщ",
        1.06f to "Æ",
        1.15f to "WŒЉЊЖШЩЮ",
        1.25f to "‰№"
    )

    private val CLASS_EMS: Map<Char, Float> = buildMap {
        for ((em, characters) in CLASSES) characters.forEach { put(it, em) }
    }

    /** A combining mark after a letter with no composed form: it can widen a slender one. */
    private const val MARK_EM = 0.16f
    private const val FULL_EM = 1.0f
    private const val PICTOGRAPH_EM = 1.4f

    /** Combining diacritical marks, drawn over or under the letter before them. */
    private val COMBINING_MARKS = 0x0300..0x036F

    /**
     * The horn, which sticks out to the right of its letter (a letter built with it, as Vietnamese
     * `ơ`, is measured whole), and the dot above right, which these faces leave to a fallback that
     * draws it on its own: alone, after a letter, they are not named.
     */
    private val SPACING_MARKS = setOf(0x031B, 0x0358)

    /** The zero-width non-joiner and joiner, and the text and emoji variation selectors. */
    private val JOINERS = setOf(0x200C, 0x200D, 0xFE0E, 0xFE0F)

    /** Taken out of a name: each offers a break, or a hyphen, where nothing shows. */
    private const val INVISIBLE_BREAKS = "\u00AD\u200B\u2060\uFEFF"

    /**
     * East Asian wide characters, a full em: Hangul Jamo's leading consonants, the CJK radicals,
     * symbols and punctuation (not the tone marks among them), kana, Bopomofo, Hangul compatibility
     * Jamo, the enclosed and compatibility CJK blocks, the unified ideographs, Hangul syllables,
     * compatibility ideographs, the vertical forms, and the fullwidth forms.
     */
    private val FULL_WIDTH = listOf(
        0x1100..0x115F,
        0x2E80..0x2FDF,
        0x3000..0x3029,
        0x3030..0x303F,
        0x3041..0x30FF,
        0x3105..0x318F,
        0x3200..0x33FF,
        0x3400..0x4DBF,
        0x4E00..0x9FFF,
        0xAC00..0xD7A3,
        0xF900..0xFAFF,
        0xFE30..0xFE4F,
        0xFF01..0xFF60,
        0xFFE0..0xFFE6
    )

    /** Emoji and the pictographs before them: symbols, dingbats, and the supplementary emoji blocks. */
    private val PICTOGRAPHS = listOf(
        0x2600..0x27BF,
        0x1F100..0x1F1FF,
        0x1F300..0x1F64F,
        0x1F680..0x1F6FF,
        0x1F900..0x1F9FF,
        0x1FA70..0x1FAFF
    )
}
