package app.openhikes.widget

import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailStatsPresentation
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailStatsLayoutTest {
    /** Every character half as wide as the text is tall: the shape of a sans-serif, without a font. */
    private val measure = TrailStatsTextMeasure { text, sizeDp, _ -> text.length * sizeDp * HALF }
    private fun metric() = FormattedTrailWidgetMetric(
        kind = TrailWidgetMetricKind.HIGH_POINT,
        value = "1,040 m",
        spokenLabel = "Highest point",
        accessibilityPhrase = "Highest point 1,040 meters"
    )

    private val line = TrailStatsPresentation.Line(TrailStatsPresentation.LineGlyph.CLIMB, "95 m still to climb", "")

    private val walk = TrailStatsPresentation(
        title = "Pine Ridge Loop",
        stateGlyph = null,
        heading = "40m left",
        detail = "3.2 km · arrive about 15:46",
        chips = emptyList(),
        progress = TrailStatsPresentation.Progress(fraction = 0.62, percent = "62%"),
        lines = listOf(line, line),
        grid = List(6) { metric() },
        profile = TrailStatsProfile.of(listOf(620.0, 1_040.0, 625.0), position = 0.62),
        isGridProminent = false,
        spokenLead = emptyList()
    )

    @Test
    fun theMediumSizeGivesThePanelThreeTenthsAndTheFullHeight() {
        val layout = TrailStatsLayout.of(
            widthDp = 300f,
            heightDp = 155f,
            fontScale = 1f,
            presentation = walk,
            measure = measure
        )

        assertThat(layout.isLarge).isFalse()
        assertThat(layout.panelWidthDp).isEqualTo(90f)
        assertThat(layout.panelHeightDp).isEqualTo(155f)
        assertThat(layout.figuresWidthDp(300f)).isEqualTo(
            300f - 90f - TrailStatsLayout.MARGIN_DP - TrailStatsLayout.PANEL_GAP_DP
        )
    }

    @Test
    fun theMediumSizeDropsItsLowerLinesBeforeItsDetailAndItsBar() {
        val standard = TrailStatsLayout.of(300f, 155f, fontScale = 1f, presentation = walk, measure = measure)
        val taller = TrailStatsLayout.of(320f, 200f, fontScale = 1f, presentation = walk, measure = measure)
        val larger = TrailStatsLayout.of(300f, 155f, fontScale = 1.3f, presentation = walk, measure = measure)
        val largest = TrailStatsLayout.of(300f, 155f, fontScale = 2f, presentation = walk, measure = measure)

        assertThat(
            listOf(standard.showsProgress, standard.showsDetail, standard.lineCount)
        ).containsExactly(true, true, 1)
        assertThat(taller.lineCount).isEqualTo(2)
        assertThat(listOf(larger.showsProgress, larger.showsDetail, larger.lineCount)).containsExactly(true, true, 0)
        // Text this large leaves no room for the bar, and the line under the heading fits at no
        // size the widget sets it at, so both go; the first line fits once it is set smaller.
        assertThat(
            listOf(largest.showsProgress, largest.showsDetail, largest.lineCount)
        ).containsExactly(false, false, 1)
        assertThat(largest.lineSp).isLessThan(TrailStatsLayout.LINE_SP)
    }

    @Test
    fun withNoBarTheLinesTakeItsPlace() {
        val idle = walk.copy(progress = null, detail = null)

        val layout = TrailStatsLayout.of(300f, 155f, fontScale = 1f, presentation = idle, measure = measure)

        assertThat(layout.showsProgress).isFalse()
        assertThat(layout.showsDetail).isFalse()
        assertThat(layout.lineCount).isEqualTo(2)
    }

    @Test
    fun theLargeSizesPanelIsANarrowMapAtMostHalfTheHeightWithTheGridAndProfileUnderIt() {
        val layout = TrailStatsLayout.of(300f, 320f, fontScale = 1f, presentation = walk, measure = measure)

        assertThat(layout.isLarge).isTrue()
        assertThat(layout.panelWidthDp).isEqualTo(90f)
        // 90 dp wide at a tall map's 0.638 is 141 dp, under half of 320.
        assertThat(layout.panelHeightDp).isEqualTo(141f)
        assertThat(layout.gridCount).isEqualTo(6)
        assertThat(layout.gridColumns).isEqualTo(TrailStatsLayout.GRID_COLUMNS)
        assertThat(layout.profileHeightDp).isAtLeast(TrailStatsLayout.LEAST_PROFILE_DP)
        assertThat(
            TrailStatsLayout.of(300f, 250f, fontScale = 1f, presentation = walk, measure = measure).panelHeightDp
        ).isEqualTo(125f)
    }

    @Test
    fun theLargeSizeGivesUpItsProfileThenRowsOfItsGridToLargerText() {
        val standard = TrailStatsLayout.of(300f, 320f, fontScale = 1f, presentation = walk, measure = measure)
        val larger = TrailStatsLayout.of(300f, 320f, fontScale = 1.5f, presentation = walk, measure = measure)
        val largest = TrailStatsLayout.of(300f, 320f, fontScale = 2f, presentation = walk, measure = measure)

        assertThat(larger.profileHeightDp).isLessThan(standard.profileHeightDp)
        assertThat(larger.gridCount).isEqualTo(6)
        assertThat(largest.panelHeightDp).isGreaterThan(141f)
        // The labels fit three columns at no size, so the grid gives up a column rather than cut them.
        assertThat(largest.gridColumns).isEqualTo(2)
        assertThat(largest.gridCount).isEqualTo(2)
        assertThat(largest.profileHeightDp).isEqualTo(0f)
    }

    @Test
    fun aRecordingsGridIsTwoColumnsAndHasNoProfile() {
        val recording = walk.copy(
            progress = null,
            profile = null,
            grid = List(4) { metric() },
            isGridProminent = true
        )

        val layout = TrailStatsLayout.of(300f, 320f, fontScale = 1f, presentation = recording, measure = measure)

        assertThat(layout.gridColumns).isEqualTo(TrailStatsLayout.PROMINENT_GRID_COLUMNS)
        assertThat(layout.gridCount).isEqualTo(4)
        assertThat(layout.profileHeightDp).isEqualTo(0f)
    }

    @Test
    fun theHeadingIsSetSmallerToFitItsLineThenTakesASecondLine() {
        val fits = TrailStatsLayout.of(300f, 155f, 1f, walk, measure)
        // 22 characters at 24 sp is 264 dp, past the 188 dp beside the panel: 16.5 sp fits it.
        val longer = TrailStatsLayout.of(300f, 155f, 1f, walk.copy(heading = "Noch 1 Std. 19 Min. ab"), measure)
        // 40 characters fit no single line down to six tenths of its size; over two lines they fit.
        val longest = TrailStatsLayout.of(
            300f,
            155f,
            1f,
            walk.copy(heading = "Залишилося приблизно 10 год 59 хв ходьби"),
            measure
        )

        assertThat(listOf(fits.headingSp, fits.headingLines)).containsExactly(TrailStatsLayout.HEADING_SP, 1)
        assertThat(longer.headingLines).isEqualTo(1)
        assertThat(longer.headingSp).isAtMost(16.5f)
        assertThat(longer.headingSp).isAtLeast(TrailStatsLayout.HEADING_SP * TrailStatsLayout.LEAST_HEADING_SCALE)
        assertThat(longest.headingLines).isEqualTo(2)
        // Two heading lines take the room of the lower lines first.
        assertThat(longest.lineCount).isLessThan(fits.lineCount + 1)
    }

    @Test
    fun aLineThatFitsAtNoSizeIsLeftOutRatherThanCut() {
        val tooLong = TrailStatsPresentation.Line(TrailStatsPresentation.LineGlyph.HEIGHTS, "x".repeat(60), "")
        val layout = TrailStatsLayout.of(
            320f,
            200f,
            1f,
            walk.copy(detail = "y".repeat(60), lines = listOf(line, tooLong)),
            measure
        )

        assertThat(layout.showsDetail).isFalse()
        assertThat(layout.lineCount).isEqualTo(1)
    }

    @Test
    fun theLineStartsUnderTheBandTheTemperatureTakesAcrossThePanel() {
        val none = TrailStatsLayout.of(300f, 155f, 1f, walk, measure)
        val mild = TrailStatsLayout.of(300f, 155f, 1f, walk, measure, temperature = "14°")

        assertThat(none.weatherSp).isNull()
        assertThat(none.panelLineTopDp).isEqualTo(0f)
        assertThat(mild.weatherSp).isEqualTo(TrailStatsLayout.WEATHER_SP)
        // Its inset, a line of 12 sp text and its padding above and below.
        assertThat(mild.panelLineTopDp).isWithin(1e-3f).of(8f + 12f * 1.35f + 4f)
        // The rest of the layout is the one without a temperature.
        assertThat(mild.copy(weatherSp = null, panelLineTopDp = 0f)).isEqualTo(none)
    }

    @Test
    fun theTemperatureShrinksToTheNarrowestPanelAtTheLargestTextAndALineStillFitsUnderIt() {
        // The narrowest and shortest the widget resizes to, at twice the text size.
        val layout = TrailStatsLayout.of(250f, 110f, 2f, walk, measure, temperature = "−12°")

        val weatherSp = checkNotNull(layout.weatherSp)
        assertThat(weatherSp).isLessThan(TrailStatsLayout.WEATHER_SP)
        assertThat(weatherSp).isAtLeast(TrailStatsLayout.WEATHER_SP * TrailStatsLayout.LEAST_TEXT_SCALE)
        // Four characters at twice its size, half as wide as tall, inside the inset and padding on both sides.
        val room = layout.panelWidthDp - 2 * (TrailStatsLayout.WEATHER_INSET_DP + TrailStatsLayout.WEATHER_PADDING_H_DP)
        assertThat(4 * weatherSp * 2f * HALF).isAtMost(room)
        assertThat(layout.panelLineTopDp).isWithin(1e-3f).of(8f + weatherSp * 2f * 1.35f + 4f)
        assertThat(110f - layout.panelLineTopDp - 2 * TrailStatsLayout.PANEL_INSET_DP).isGreaterThan(30f)
    }

    @Test
    fun aTemperatureThatFitsThePanelAtNoSizeIsLeftOffItAndTheLineHasThePanel() {
        val layout = TrailStatsLayout.of(250f, 110f, 2f, walk, measure, temperature = "x".repeat(12))

        assertThat(layout.weatherSp).isNull()
        assertThat(layout.panelLineTopDp).isEqualTo(0f)
    }

    private companion object {
        const val HALF = 0.5f
    }
}
