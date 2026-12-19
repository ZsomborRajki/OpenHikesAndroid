package app.openhikes.wear.tile

import android.app.Application
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [TileDetailLine]'s character classes against real glyphs: every character the estimate gives a
 * width is no wider than its class in any of [TileReferenceFaces]' six faces, so a character the
 * classes name and do not bound fails here, not on a hiker's watch.
 */
// Native graphics measures the faces' real advances.
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class)
class TileDetailLineWidthTest {
    @Test
    fun everyCharacterTheClassesNameIsNoWiderThanItsClassInAnyReferenceFace() {
        val named = (0..LAST_CODE_POINT)
            .filterNot { it in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code }
            .mapNotNull { codePoint -> TileDetailLine.advanceEm(codePoint)?.let { codePoint to it } }
            .filterNot { (codePoint, _) -> Character.getType(codePoint) == Character.NON_SPACING_MARK.toInt() }
            .filter { (_, em) -> em > 0f }
        val wider = TileReferenceFaces.all.flatMap { (face, typeface) ->
            val paint = paint(typeface)
            named.mapNotNull { (codePoint, em) ->
                val character = String(Character.toChars(codePoint))
                val measured = paint.measureText(character) / SIZE_PX
                "${unicode(codePoint)} “$character” in $face: $measured em, its class $em".takeIf { measured > em }
            }
        }

        // Latin, Cyrillic and Greek with their accented letters, the CJK blocks, and the emoji.
        assertThat(named.size).isGreaterThan(MIN_NAMED_CHARACTERS)
        assertThat(wider).isEmpty()
    }

    @Test
    fun aMarkOrJoinerAddsNoMoreThanItsClassToTheLetterBeforeIt() {
        val drawnOnALetter = (0..LAST_CODE_POINT)
            .filter { Character.getType(it) == Character.NON_SPACING_MARK.toInt() || it in JOINERS }
            .mapNotNull { codePoint -> TileDetailLine.advanceEm(codePoint)?.let { codePoint to it } }
        val widening = TileReferenceFaces.all.flatMap { (face, typeface) ->
            val paint = paint(typeface)
            BASES.flatMap { base ->
                val letter = paint.measureText(base)
                drawnOnALetter.mapNotNull { (codePoint, em) ->
                    val added = (paint.measureText(base + String(Character.toChars(codePoint))) - letter) / SIZE_PX
                    "${unicode(codePoint)} after $base in $face adds $added em, its class $em"
                        .takeIf { added > em + ROUNDING_EM }
                }
            }
        }

        assertThat(drawnOnALetter.map { it.first }).containsAtLeastElementsIn(JOINERS + 0x0301)
        assertThat(widening).isEmpty()
    }

    private fun unicode(codePoint: Int) = "U+%04X".format(Locale.ROOT, codePoint)

    private fun paint(typeface: Typeface) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.typeface = typeface
        textSize = SIZE_PX
    }

    private companion object {
        /** Large enough that a glyph's advance rounds to a thousandth of an em. */
        const val SIZE_PX = 1_000f
        const val ROUNDING_EM = 0.001f

        /** The zero-width non-joiner and joiner, and the text and emoji variation selectors. */
        val JOINERS = listOf(0x200C, 0x200D, 0xFE0E, 0xFE0F)

        /** The last of the supplementary emoji blocks. */
        const val LAST_CODE_POINT = 0x1FAFF
        const val MIN_NAMED_CHARACTERS = 30_000

        /** A round letter, a slender one, a wide capital, and a Cyrillic and a Greek one. */
        val BASES = listOf("o", "i", "W", "ж", "ω")
    }
}
