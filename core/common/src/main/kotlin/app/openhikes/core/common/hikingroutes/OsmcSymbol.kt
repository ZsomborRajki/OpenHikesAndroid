package app.openhikes.core.common.hikingroutes

import java.text.BreakIterator
import java.util.Locale

/**
 * The waymark painted on the trees and rocks along a route, as OpenStreetMap describes it in a
 * route's `osmc:symbol` tag, as far as the hiking-routes layer draws it (`OSMCSymbol.swift` on iOS).
 *
 * The tag is `waycolour:background[:foreground][:foreground2][:text:textcolour]`: `red:white:red_bar`
 * is the Alps' red-white-red, and `blue:white:blue_bar:E4:black` adds the route's number. The way
 * colour is the line's, which the layer draws by network instead, so it is read past. A background
 * is a colour, or a colour and a ground (`white_circle`, `blue_frame`, `yellow_round`); a foreground
 * is a colour and a shape (`red_bar`, `blue_dot`, `black_triangle_line`).
 *
 * **Only a waymark the layer can draw whole is one.** A tag with a mark it does not know (the wiki
 * lists hikers, shells, wolf hooks and more), or that names no background at all, is no symbol, so
 * the route keeps its plain numbered sign: a sign with one of its marks left out is another route's
 * sign, and a hiker could follow the wrong one. iOS draws what is left instead.
 *
 * **Waymarked Trails' two-coloured diamond** `<colour>_red_diamond` ([Shape.RED_DIAMOND]), the
 * Black Forest's white-and-red and blue-and-red diamonds, is a diamond in the colour with its right
 * half red, as Waymarked Trails paints it.
 *
 * **The fields are told apart by their places**, as Waymarked Trails reads them: with one field after
 * the foreground it is a second foreground when it names one and a text in black when it does not;
 * with two they are the text and its colour; with three, a second foreground and then the text and
 * its colour. A text longer than [MAXIMUM_TEXT_LENGTH] characters is left out, not cut: a sign is
 * sixteen pixels wide, and half a number is a different number.
 *
 * **A tag is the tiles' text, not ours.** One longer than [MAXIMUM_TAG_LENGTH] is no symbol, and a
 * text carrying a control or a direction-override character is left out, so a sign never draws one.
 */
data class OsmcSymbol(
    val background: Background,
    val foregrounds: List<Foreground>,
    val text: String?,
    val textPaint: Paint
) {
    /** The colours the wiki lists, `grey` read as `gray`. */
    enum class Paint(val tag: String) {
        BLACK("black"),
        BLUE("blue"),
        BROWN("brown"),
        GRAY("gray"),
        GREEN("green"),
        ORANGE("orange"),
        PURPLE("purple"),
        RED("red"),
        WHITE("white"),
        YELLOW("yellow");

        companion object {
            // OpenStreetMap's spelling, which taggers use as often as ours.
            fun fromTag(tag: String): Paint? = if (tag == "grey") GRAY else entries.firstOrNull { it.tag == tag }
        }
    }

    /** How the background fills the sign. */
    enum class Ground(val tag: String) {
        /** A ring of the colour on white. */
        CIRCLE("circle"),

        /** A border of the colour around white. */
        FRAME("frame"),

        /** The whole sign in the colour. */
        PLAIN(""),

        /** A disc of the colour on white. */
        ROUND("round")
    }

    /** The marks the layer draws, by the wiki's names. */
    enum class Shape(val tag: String) {
        ARCH("arch"),
        BACKSLASH("backslash"),
        BAR("bar"),
        CIRCLE("circle"),
        CORNER("corner"),
        CROSS("cross"),
        DIAMOND("diamond"),
        DIAMOND_LEFT("diamond_left"),
        DIAMOND_LINE("diamond_line"),
        DIAMOND_RIGHT("diamond_right"),
        DOT("dot"),
        FORK("fork"),
        L_SHAPE("L"),
        LOWER("lower"),
        POINTER("pointer"),
        RECTANGLE("rectangle"),

        /** A diamond in the foreground's colour with its right half red, as Waymarked Trails reads it. */
        RED_DIAMOND("red_diamond"),
        RECTANGLE_LINE("rectangle_line"),
        RIGHT("right"),
        SLASH("slash"),
        STRIPE("stripe"),
        TRIANGLE("triangle"),
        TRIANGLE_LINE("triangle_line"),
        TRIANGLE_TURNED("triangle_turned"),
        TURNED_T("turned_T"),
        X_SHAPE("x");

        companion object {
            fun fromTag(tag: String): Shape? = entries.firstOrNull { it.tag == tag }
        }
    }

    data class Background(val paint: Paint, val ground: Ground) {
        /** The background as a tag writes it: `white`, `white_circle`. */
        val tag: String
            get() = if (ground == Ground.PLAIN) paint.tag else "${paint.tag}_${ground.tag}"
    }

    data class Foreground(val paint: Paint, val shape: Shape) {
        /** The foreground as a tag writes it: `red_bar`. */
        val tag: String
            get() = "${paint.tag}_${shape.tag}"
    }

    /**
     * The symbol as a tag that reads back to it ([parse]), every field in its place: a way colour
     * that is never drawn, the background, both foregrounds, the text and its colour. It holds no
     * shape the tag had and this layer cannot draw, so two tags that draw the same sign write one.
     */
    val canonicalTag: String
        get() = listOf(
            CANONICAL_WAY_COLOUR,
            background.tag,
            foregrounds.getOrNull(0)?.tag.orEmpty(),
            foregrounds.getOrNull(1)?.tag.orEmpty(),
            text.orEmpty(),
            textPaint.tag
        ).joinToString(SEPARATOR)

    companion object {
        /** The longest text a sign carries; a longer one is left out. */
        const val MAXIMUM_TEXT_LENGTH = 4

        /** The longest tag read at all: the wiki's longest example is about forty characters. */
        const val MAXIMUM_TAG_LENGTH = 64

        private const val SEPARATOR = ":"
        private const val PART_SEPARATOR = '_'
        private const val CANONICAL_WAY_COLOUR = "black"

        /** The first field past the way colour, the background and a foreground. */
        private const val FIRST_EXTRA_FIELD = 3

        /**
         * The symbol [tag] describes, or `null` when it names no background the layer can draw, or a
         * mark it cannot.
         */
        fun parse(tag: String?): OsmcSymbol? {
            val fields = tag?.takeIf { it.length <= MAXIMUM_TAG_LENGTH }?.split(SEPARATOR)?.map { it.trim() }
            val background = fields?.getOrNull(1)?.let(::background) ?: return null
            val rest = fields.drop(FIRST_EXTRA_FIELD)
            val marks = fields.drop(2).take(1).toMutableList()
            var words: String? = null
            var paint: String? = null
            when (rest.size) {
                0 -> Unit
                1 -> if (namesAMark(rest[0])) marks.add(rest[0]) else words = rest[0]
                2 -> {
                    words = rest[0]
                    paint = rest[1]
                }
                else -> {
                    marks.add(rest[0])
                    words = rest[1]
                    paint = rest[2]
                }
            }
            // A mark the layer cannot draw would leave another route's sign: see the class header.
            val text = words?.takeIf(::isDrawableText)
            return OsmcSymbol(
                background = background,
                foregrounds = marks.mapNotNull(::foreground),
                text = text,
                textPaint = text?.let { paint?.let(Paint::fromTag) } ?: Paint.BLACK
            ).takeUnless { marks.any { mark -> mark.isNotEmpty() && foreground(mark) == null } }
        }

        /** Whether [field] is a colour and a shape, `red_dot` or `red_hexagon`, drawn or not, rather than a text. */
        private fun namesAMark(field: String): Boolean =
            foreground(field) != null || field.substringBefore(PART_SEPARATOR, "").let(Paint::fromTag) != null

        private fun isDrawableText(words: String): Boolean = words.isNotEmpty() &&
            characterCount(words) <= MAXIMUM_TEXT_LENGTH &&
            words.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() } &&
            !hasStackedMarks(words, MAXIMUM_TEXT_LENGTH)

        /**
         * Whether [text] carries more than [limit] combining marks: one each is what an accented
         * letter or a vowel sign needs, and a pile of them on one letter (Zalgo) is drawn far above
         * and below a sixteen-pixel sign, over its frame and the map around it.
         */
        internal fun hasStackedMarks(text: String, limit: Int): Boolean = text.count {
            val type = Character.getType(it)
            type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt()
        } > limit

        /** Extended grapheme clusters, as a hiker counts the characters of a number. */
        private fun characterCount(text: String): Int {
            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(text)
            var count = 0
            while (iterator.next() != BreakIterator.DONE) count += 1
            return count
        }

        private fun background(field: String): Background? {
            val parts = field.split(PART_SEPARATOR, limit = 2)
            val paint = Paint.fromTag(parts[0])
            val ground = if (parts.size == 1) {
                Ground.PLAIN
            } else {
                Ground.entries.firstOrNull { it.tag == parts[1] && it != Ground.PLAIN }
            }
            return if (paint != null && ground != null) Background(paint, ground) else null
        }

        private fun foreground(field: String): Foreground? {
            val parts = field.split(PART_SEPARATOR, limit = 2)
            val paint = Paint.fromTag(parts[0])
            val shape = parts.getOrNull(1)?.let(Shape::fromTag)
            return if (paint != null && shape != null) Foreground(paint, shape) else null
        }
    }
}
