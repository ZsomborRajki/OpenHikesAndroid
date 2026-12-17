package app.openhikes.core.common.hikingroutes

import app.openhikes.core.common.hikingroutes.OsmcSymbol.Background
import app.openhikes.core.common.hikingroutes.OsmcSymbol.Foreground
import app.openhikes.core.common.hikingroutes.OsmcSymbol.Ground
import app.openhikes.core.common.hikingroutes.OsmcSymbol.Paint
import app.openhikes.core.common.hikingroutes.OsmcSymbol.Shape
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * `osmc:symbol` read the way the OpenStreetMap wiki writes it: a way colour read past, a background,
 * up to two foregrounds, and a text with its colour told apart from them by their places, and left
 * out when it is too long for a sign (ported from the iOS app's `OSMCSymbolTests`); and the tiles'
 * broken and hostile tags, and marks the layer cannot draw, never more than a plain sign.
 */
class OsmcSymbolTest {
    @Test
    fun theAlpsRedWhiteRedIsAWhiteSignWithARedBar() {
        val symbol = OsmcSymbol.parse("red:white:red_bar")!!
        assertThat(symbol.background).isEqualTo(Background(Paint.WHITE, Ground.PLAIN))
        assertThat(symbol.foregrounds).containsExactly(Foreground(Paint.RED, Shape.BAR))
        assertThat(symbol.text).isNull()
    }

    @Test
    fun aTextAndItsPaintAreTheLastTwoFields() {
        val symbol = OsmcSymbol.parse("blue:white:blue_bar:E4:black")!!
        assertThat(symbol.foregrounds).containsExactly(Foreground(Paint.BLUE, Shape.BAR))
        assertThat(symbol.text).isEqualTo("E4")
        assertThat(symbol.textPaint).isEqualTo(Paint.BLACK)
    }

    @Test
    fun anEmptyForegroundLeavesTheTextWhereItIs() {
        val symbol = OsmcSymbol.parse("red:white::443:black")!!
        assertThat(symbol.foregrounds).isEmpty()
        assertThat(symbol.text).isEqualTo("443")
    }

    @Test
    fun twoForegroundsAreBothDrawnAndAShapesNameKeepsItsUnderscores() {
        val symbol = OsmcSymbol.parse("yellow:yellow_round:green_triangle_line:black_dot")!!
        assertThat(symbol.background).isEqualTo(Background(Paint.YELLOW, Ground.ROUND))
        assertThat(symbol.foregrounds).containsExactly(
            Foreground(Paint.GREEN, Shape.TRIANGLE_LINE),
            Foreground(Paint.BLACK, Shape.DOT)
        ).inOrder()
        assertThat(symbol.text).isNull()
    }

    @Test
    fun theWikisBackgroundsWithAShapeReadAsTheirGrounds() {
        val cases = mapOf(
            "blue:blue_frame" to Ground.FRAME,
            "red:red_circle" to Ground.CIRCLE,
            "green:green_round" to Ground.ROUND,
            "black:black" to Ground.PLAIN
        )
        for ((tag, ground) in cases) assertThat(OsmcSymbol.parse(tag)?.background?.ground).isEqualTo(ground)
    }

    @Test
    fun openStreetMapsSpellingOfGrayIsReadAsGray() {
        assertThat(OsmcSymbol.parse("grey:grey")?.background?.paint).isEqualTo(Paint.GRAY)
    }

    @Test
    fun aTagWithAMarkTheLayerCannotDrawIsNoSymbolRatherThanAnotherRoutesSign() {
        // Real tags: a red dot alone, a plain blue or white sign, would be another route's waymark.
        for (tag in listOf(
            "red:white:red_hiker:red_dot",
            "blue:blue:shell_modern",
            "red:white:red_bowl",
            "red:white:black_diamond_line:red_hexagon",
            "red:white:pink_bar:red_dot:E4:pink",
            "red:white:K:green"
        )) {
            assertThat(OsmcSymbol.parse(tag)).isNull()
        }
    }

    @Test
    fun theBlackForestsTwoColouredDiamondsAreADiamondWithARedRightHalf() {
        // Waymarked Trails reads `<colour>_red_diamond` as a diamond in the colour, its right half red.
        val cases = mapOf(
            "red:yellow:white_red_diamond" to Paint.WHITE,
            "red:yellow:blue_red_diamond" to Paint.BLUE,
            "red:white:black_red_diamond" to Paint.BLACK
        )
        for ((tag, paint) in cases) {
            val symbol = OsmcSymbol.parse(tag)!!
            assertThat(symbol.foregrounds).containsExactly(Foreground(paint, Shape.RED_DIAMOND))
            assertThat(OsmcSymbol.parse(symbol.canonicalTag)).isEqualTo(symbol)
        }
    }

    @Test
    fun aTagWithNoBackgroundTheLayerCanDrawIsNoSymbol() {
        for (tag in listOf("red", "red:pink", "red:white_star:red_bar", "", ":", "::::::", null)) {
            assertThat(OsmcSymbol.parse(tag)).isNull()
        }
    }

    @Test
    fun oneFieldAfterTheForegroundIsATextInBlackWhenItNamesNoShape() {
        val symbol = OsmcSymbol.parse("red:white:red_bar:E4")!!
        assertThat(symbol.foregrounds).containsExactly(Foreground(Paint.RED, Shape.BAR))
        assertThat(symbol.text).isEqualTo("E4")
        assertThat(symbol.textPaint).isEqualTo(Paint.BLACK)
    }

    @Test
    fun threeFieldsAfterTheForegroundAreASecondForegroundATextAndItsPaint() {
        val symbol = OsmcSymbol.parse("blue:white:blue_bar:red_dot:E4:yellow")!!
        assertThat(symbol.foregrounds).containsExactly(
            Foreground(Paint.BLUE, Shape.BAR),
            Foreground(Paint.RED, Shape.DOT)
        ).inOrder()
        assertThat(symbol.text).isEqualTo("E4")
        assertThat(symbol.textPaint).isEqualTo(Paint.YELLOW)
    }

    @Test
    fun aTextTooLongForASignIsLeftOutRatherThanCutAndTheWaymarkIsKept() {
        val symbol = OsmcSymbol.parse("red:white:red_bar:VA-A44:black")!!
        assertThat(symbol.text).isNull()
        assertThat(symbol.foregrounds).containsExactly(Foreground(Paint.RED, Shape.BAR))
        assertThat(OsmcSymbol.parse("red:white:red_bar:412j:black")?.text).isEqualTo("412j")
    }

    @Test
    fun aTextIsCountedInWholeCharactersAndRightToLeftTextIsKept() {
        assertThat(OsmcSymbol.parse("red:white:red_bar:🇫🇷🇩🇪:black")?.text).isEqualTo("🇫🇷🇩🇪")
        assertThat(OsmcSymbol.parse("blue:white:blue_bar:שביל:black")?.text).isEqualTo("שביל")
        assertThat(OsmcSymbol.parse("green:white:green_dot:٣٤:black")?.text).isEqualTo("٣٤")
    }

    @Test
    fun aTextCarryingAControlOrDirectionOverrideIsLeftOut() {
        for (text in listOf("‮E4", "E\u00004", "A‏B", "⁦E4", "E\n4")) {
            val symbol = OsmcSymbol.parse("red:white:red_bar:$text:black")
            assertThat(symbol?.text).isNull()
            assertThat(symbol?.foregrounds).containsExactly(Foreground(Paint.RED, Shape.BAR))
        }
    }

    @Test
    fun aTextPiledWithCombiningMarksIsLeftOutAndAnAccentIsKept() {
        val zalgo = "E" + "\u0301".repeat(12)
        val symbol = OsmcSymbol.parse("red:white:red_bar:$zalgo:black")!!
        assertThat(symbol.text).isNull()
        assertThat(symbol.foregrounds).containsExactly(Foreground(Paint.RED, Shape.BAR))
        assertThat(OsmcSymbol.parse("red:white:red_bar:Ö\u0301:black")?.text).isEqualTo("Ö\u0301")
        assertThat(OsmcSymbol.parse("red:white:red_bar:कि:black")?.text).isEqualTo("कि")
    }

    @Test
    fun aTagTooLongToBeAWaymarkIsNone() {
        assertThat(OsmcSymbol.parse("red:white:red_bar:" + "x".repeat(OsmcSymbol.MAXIMUM_TAG_LENGTH))).isNull()
        assertThat(OsmcSymbol.parse("red:" + ":".repeat(10_000))).isNull()
    }

    @Test
    fun anUnknownTextColourIsBlackAndAnUnknownWaymarkColourIsNoSymbol() {
        val symbol = OsmcSymbol.parse("red:white:red_bar:red_dot:E4:pink")!!
        assertThat(symbol.foregrounds).containsExactly(
            Foreground(Paint.RED, Shape.BAR),
            Foreground(Paint.RED, Shape.DOT)
        ).inOrder()
        assertThat(symbol.textPaint).isEqualTo(Paint.BLACK)
        assertThat(OsmcSymbol.parse("red:white:pink_bar")).isNull()
        assertThat(OsmcSymbol.parse("RED:WHITE:RED_BAR")).isNull()
        assertThat(OsmcSymbol.parse(" red : white : red_bar ")?.foregrounds)
            .containsExactly(Foreground(Paint.RED, Shape.BAR))
    }

    @Test
    fun aSymbolsCanonicalTagReadsBackToItAndTwoTagsThatDrawTheSameWriteOne() {
        val tags = listOf(
            "red:white:red_bar",
            "blue:white:blue_bar:E4:black",
            "red:white::443:black",
            "yellow:yellow_round:green_triangle_line:black_dot",
            "blue:white:blue_bar:red_dot:E4:yellow",
            "green:green_frame",
            "black:white:black_L"
        )
        for (tag in tags) {
            val symbol = OsmcSymbol.parse(tag)!!
            assertThat(OsmcSymbol.parse(symbol.canonicalTag)).isEqualTo(symbol)
        }
        assertThat(OsmcSymbol.parse("red:white:red_bar")!!.canonicalTag)
            .isEqualTo(OsmcSymbol.parse("blue : white:red_bar:")!!.canonicalTag)
    }
}
