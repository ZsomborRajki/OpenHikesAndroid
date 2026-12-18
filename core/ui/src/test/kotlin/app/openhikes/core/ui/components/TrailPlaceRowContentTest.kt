package app.openhikes.core.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailPlaceRow
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Native graphics measures real glyphs, so a name wraps where it would on a phone.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class TrailPlaceRowContentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun atNormalTextTheDistanceSitsBesideTheName() {
        setRow(name = LONG_NAME, fontScale = 1f)

        val name = bounds(LONG_NAME)
        val distance = bounds(DISTANCE)
        assertThat(distance.left).isAtLeast(name.right)
        assertThat(distance.top).isLessThan(name.bottom)
    }

    @Test
    fun atTwoHundredPercentTheDistanceMovesUnderTheNameWhichShowsWholeBrokenBetweenWords() {
        setRow(name = LONG_NAME, fontScale = 2f)

        val name = bounds(LONG_NAME)
        val distance = bounds(DISTANCE)
        assertThat(distance.top).isAtLeast(name.bottom)
        assertThat(distance.left).isEqualTo(name.left)
        assertWholeAndBrokenOnlyBetweenWords(textLayout(LONG_NAME), minimumLines = 3)
    }

    @Test
    fun aWordTooWideToSitBesideTheDistanceMovesTheDistanceUnderTheNameAtNormalText() {
        setRow(name = LONG_WORD_NAME, fontScale = 1f, width = NARROW_ROW_WIDTH)

        val name = bounds(LONG_WORD_NAME)
        assertThat(bounds(DISTANCE).top).isAtLeast(name.bottom)
        assertWholeAndBrokenOnlyBetweenWords(textLayout(LONG_WORD_NAME), minimumLines = 2)
    }

    private fun assertWholeAndBrokenOnlyBetweenWords(layout: TextLayoutResult, minimumLines: Int) {
        val text = layout.layoutInput.text.text
        val lastLine = layout.lineCount - 1
        assertThat(layout.lineCount).isAtLeast(minimumLines)
        assertThat(layout.getLineEnd(lastLine)).isEqualTo(text.length)
        assertThat(layout.isLineEllipsized(lastLine)).isFalse()
        assertThat(layout.didOverflowHeight).isFalse()
        for (line in 0 until lastLine) {
            assertThat(text[layout.getLineEnd(line) - 1].isWhitespace()).isTrue()
        }
    }

    private fun setRow(name: String, fontScale: Float, width: Dp = ROW_WIDTH) {
        val row = TrailPlaceRow(
            place = TrailPoint(
                id = "parking",
                hikeId = HikeId("hike"),
                coordinate = GeoCoordinate(47.7192, 12.8338),
                name = name,
                symbol = TrailPlaceSymbol.PARKING.rawValue
            )
        )
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.width(width)) {
                        TrailPlaceRowContent(
                            row = row,
                            distanceUnit = DistanceUnit.METRIC,
                            trailingDistanceMeters = DISTANCE_METERS
                        )
                    }
                }
            }
        }
    }

    private fun bounds(text: String): DpRect =
        composeRule.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private companion object {
        /** The name column of a Places Nearby row beside its Add button on a 411 dp phone. */
        val ROW_WIDTH = 333.dp
        val NARROW_ROW_WIDTH = 260.dp
        const val DISTANCE_METERS = 260.0
        const val DISTANCE = "260 m"
        const val LONG_NAME = "Wanderparkplatz Thumsee am Fuß des Ristfeuchthorns"
        const val LONG_WORD_NAME = "Wanderparkplatzzufahrt Thumsee"
    }
}
