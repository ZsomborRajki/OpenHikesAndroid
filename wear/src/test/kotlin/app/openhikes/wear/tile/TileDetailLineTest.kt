package app.openhikes.wear.tile

import androidx.wear.protolayout.DeviceParametersBuilders
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The tile's choice between the distance and its trail's name, on the watches of the screenshot
 * matrix: a small (192 dp) and a large (227 dp) round watch, at the default font size and the
 * largest.
 */
class TileDetailLineTest {
    @Test
    fun aNameThatFitsFollowsTheDistance() {
        assertThat(TileDetailLine.text(DISTANCE, "Kienbergklamm to Thumsee", SMALL))
            .isEqualTo("5.2\u00A0km · Kienbergklamm to Thumsee")
        assertThat(TileDetailLine.text(DISTANCE, "Kienbergklamm to Thumsee", LARGE))
            .isEqualTo("5.2\u00A0km · Kienbergklamm to Thumsee")
    }

    @Test
    fun atTheLargestFontOnASmallWatchTheSameNameIsLeftOutRatherThanCut() {
        assertThat(TileDetailLine.text(DISTANCE, "Kienbergklamm to Thumsee", SMALL_LARGEST)).isEqualTo(DISTANCE)
        assertThat(TileDetailLine.text(DISTANCE, "Thumsee Loop", SMALL_LARGEST))
            .isEqualTo("5.2\u00A0km · Thumsee Loop")
    }

    @Test
    fun aLargeWatchKeepsANameASmallOneHasNoRoomFor() {
        val name = "Thumsee and Höllenbachalm loop"

        assertThat(TileDetailLine.text(DISTANCE, name, LARGE_LARGEST)).isEqualTo("5.2\u00A0km · $name")
        assertThat(TileDetailLine.text(DISTANCE, name, SMALL_LARGEST)).isEqualTo(DISTANCE)
    }

    /** The pair the tile's goldens show: the last letter that fits, and one more. */
    @Test
    fun aNameJustFitsAndOneLetterMoreDoesNot() {
        assertThat(TileDetailLine.fits("5.2\u00A0km · $JUST_FITS", SMALL)).isTrue()
        assertThat(TileDetailLine.fits("5.2\u00A0km · $JUST_DOES_NOT_FIT", SMALL)).isFalse()
    }

    @Test
    fun aWordWiderThanALineLeavesTheNameOutWhateverRoomTwoLinesWouldHave() {
        val word = "Wanderparkplatzzufahrtsstraße"

        assertThat(TileDetailLine.widthDp(word, SMALL)).isLessThan(2 * TileDetailLine.roomDp(SMALL))
        assertThat(TileDetailLine.fits(word, SMALL)).isFalse()
        assertThat(TileDetailLine.text(DISTANCE, word, SMALL)).isEqualTo(DISTANCE)
    }

    @Test
    fun aNoBreakSpaceHoldsTheWordsOnEitherSideTogether() {
        // Six distances held together by no-break spaces are one word too wide for a line.
        val held = List(6) { DISTANCE }.joinToString(separator = "\u00A0")
        val free = List(6) { DISTANCE }.joinToString(separator = " ")

        assertThat(TileDetailLine.fits(held, SMALL)).isFalse()
        assertThat(TileDetailLine.fits(free, SMALL)).isTrue()
    }

    @Test
    fun aCharacterTheClassesDoNotNameLeavesTheNameOut() {
        // Hebrew, the Israel National Trail; Tamil, a hill path; a horn on a letter with no composed form.
        for (name in listOf("שביל ישראל", "மலைப் பாதை", "Px\u031B")) {
            assertThat(TileDetailLine.widthDp(name, LARGE)).isPositiveInfinity()
            assertThat(TileDetailLine.text(DISTANCE, name, LARGE)).isEqualTo(DISTANCE)
        }
    }

    @Test
    fun aCjkCharacterCountsAFullEmAndAnEmojiMore() {
        assertThat(TileDetailLine.widthDp("富士山", SMALL)).isAtLeast(3 * BODY_SMALL_SP)
        assertThat(TileDetailLine.widthDp("🌲", SMALL)).isGreaterThan(BODY_SMALL_SP)
        assertThat(TileDetailLine.text(DISTANCE, "Thumsee 🌲", LARGE)).isEqualTo("5.2\u00A0km · Thumsee 🌲")
    }

    /** The first review's name: a forced break would have spent a line the estimate never counted. */
    @Test
    fun aLineBreakInsideANameIsASpaceOnTheTile() {
        assertThat(TileDetailLine.text(DISTANCE, "Kienberg\nRidge\nTrail", LARGE))
            .isEqualTo("5.2\u00A0km · Kienberg Ridge Trail")
        assertThat(TileDetailLine.text(DISTANCE, "Kienberg\nRidge\nTrail", SMALL_LARGEST))
            .isEqualTo("5.2\u00A0km · Kienberg Ridge Trail")
    }

    @Test
    fun everyRunOfSpacesBreaksAndControlsInANameIsOneSpace() {
        val name = "\tKienberg\r\n\u2028Ridge\u0085 \u3000Trail\u2029\u000B\u000CLoop\u2003 "

        assertThat(TileDetailLine.shownName(name)).isEqualTo("Kienberg Ridge Trail Loop")
    }

    @Test
    fun aSoftHyphenOrZeroWidthSpaceIsTakenOutAndANoBreakSpaceStays() {
        assertThat(TileDetailLine.shownName("Kienberg\u00ADklamm\u200B\u2060Weg\uFEFF")).isEqualTo("KienbergklammWeg")
        assertThat(TileDetailLine.shownName("Thumsee\u00A0Loop")).isEqualTo("Thumsee\u00A0Loop")
    }

    /** The joiners inside an emoji sequence hold it together: only breaks are taken out. */
    @Test
    fun anEmojiSequenceOrAFlagStaysWhole() {
        val family = "👨‍👩‍👧"
        val flag = "🇦🇹"
        val name = "Thumsee $family $flag"

        assertThat(TileDetailLine.shownName(name)).isEqualTo(name)
        assertThat(TileDetailLine.text(DISTANCE, name, LARGE)).isEqualTo("5.2 km · $name")
    }

    @Test
    fun aDirectionMarkLeavesTheNameOut() {
        assertThat(TileDetailLine.text(DISTANCE, "‏Thumsee Loop", LARGE)).isEqualTo(DISTANCE)
    }

    @Test
    fun aDecomposedAccentShowsComposed() {
        assertThat(TileDetailLine.shownName("Ho\u0308llental")).isEqualTo("Höllental")
        assertThat(TileDetailLine.text(DISTANCE, " \n ", LARGE)).isEqualTo(DISTANCE)
    }

    @Test
    fun anAccentedLetterIsAsWideAsTheLetterItIsBuiltOn() {
        assertThat(TileDetailLine.widthDp("Höllental", SMALL)).isEqualTo(TileDetailLine.widthDp("Hollental", SMALL))
        assertThat(TileDetailLine.widthDp("Éze", SMALL)).isEqualTo(TileDetailLine.widthDp("Eze", SMALL))
    }

    @Test
    fun withoutATrailTheLineIsTheDistanceAlone() {
        assertThat(TileDetailLine.text(DISTANCE, null, LARGE)).isEqualTo(DISTANCE)
        assertThat(TileDetailLine.text(DISTANCE, " ", LARGE)).isEqualTo(DISTANCE)
    }

    @Test
    fun theScreenComesFromTheRequestAndAnUnsaidFontScaleIsTakenAtTheLargest() {
        val said = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(192)
            .setScreenHeightDp(192)
            .setFontScale(1.12f)
            .setScreenShape(DeviceParametersBuilders.SCREEN_SHAPE_ROUND)
            .build()
        val unsaid = DeviceParametersBuilders.DeviceParameters.Builder()
            .setScreenWidthDp(227)
            .setScreenHeightDp(227)
            .build()

        assertThat(TileScreen.of(said)).isEqualTo(TileScreen(widthDp = 192f, fontScale = 1.12f))
        assertThat(TileScreen.of(unsaid)).isEqualTo(TileScreen(widthDp = 227f, fontScale = 1.24f))
    }

    private companion object {
        const val DISTANCE = "5.2\u00A0km"
        const val BODY_SMALL_SP = 12f
        const val JUST_FITS = "Kienbergklamm and Ristfeuchthorn hut"
        const val JUST_DOES_NOT_FIT = "Kienbergklamm and Ristfeuchthorn huts"

        val SMALL = TileScreen(widthDp = 192f, fontScale = 1f)
        val LARGE = TileScreen(widthDp = 227f, fontScale = 1f)
        val SMALL_LARGEST = TileScreen(widthDp = 192f, fontScale = 1.24f)
        val LARGE_LARGEST = TileScreen(widthDp = 227f, fontScale = 1.24f)
    }
}
