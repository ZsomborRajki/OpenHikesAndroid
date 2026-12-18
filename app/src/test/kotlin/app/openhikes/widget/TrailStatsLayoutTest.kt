package app.openhikes.widget

import app.openhikes.core.model.TrailStatsProfile
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailStatsPresentation
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TrailStatsLayoutTest {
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
        val layout = TrailStatsLayout.of(widthDp = 300f, heightDp = 155f, fontScale = 1f, presentation = walk)

        assertThat(layout.isLarge).isFalse()
        assertThat(layout.panelWidthDp).isEqualTo(90f)
        assertThat(layout.panelHeightDp).isEqualTo(155f)
        assertThat(layout.figuresWidthDp(300f)).isEqualTo(
            300f - 90f - TrailStatsLayout.MARGIN_DP - TrailStatsLayout.PANEL_GAP_DP
        )
    }

    @Test
    fun theMediumSizeDropsItsLowerLinesBeforeItsDetailAndItsBar() {
        val standard = TrailStatsLayout.of(300f, 155f, fontScale = 1f, presentation = walk)
        val taller = TrailStatsLayout.of(320f, 200f, fontScale = 1f, presentation = walk)
        val larger = TrailStatsLayout.of(300f, 155f, fontScale = 1.3f, presentation = walk)
        val largest = TrailStatsLayout.of(300f, 155f, fontScale = 2f, presentation = walk)

        assertThat(
            listOf(standard.showsProgress, standard.showsDetail, standard.lineCount)
        ).containsExactly(true, true, 1)
        assertThat(taller.lineCount).isEqualTo(2)
        assertThat(listOf(larger.showsProgress, larger.showsDetail, larger.lineCount)).containsExactly(true, true, 0)
        assertThat(
            listOf(largest.showsProgress, largest.showsDetail, largest.lineCount)
        ).containsExactly(false, false, 0)
    }

    @Test
    fun withNoBarTheLinesTakeItsPlace() {
        val idle = walk.copy(progress = null, detail = null)

        val layout = TrailStatsLayout.of(300f, 155f, fontScale = 1f, presentation = idle)

        assertThat(layout.showsProgress).isFalse()
        assertThat(layout.showsDetail).isFalse()
        assertThat(layout.lineCount).isEqualTo(2)
    }

    @Test
    fun theLargeSizesPanelIsANarrowMapAtMostHalfTheHeightWithTheGridAndProfileUnderIt() {
        val layout = TrailStatsLayout.of(300f, 320f, fontScale = 1f, presentation = walk)

        assertThat(layout.isLarge).isTrue()
        assertThat(layout.panelWidthDp).isEqualTo(90f)
        // 90 dp wide at a tall map's 0.638 is 141 dp, under half of 320.
        assertThat(layout.panelHeightDp).isEqualTo(141f)
        assertThat(layout.gridCount).isEqualTo(6)
        assertThat(layout.gridColumns).isEqualTo(TrailStatsLayout.GRID_COLUMNS)
        assertThat(layout.profileHeightDp).isAtLeast(TrailStatsLayout.LEAST_PROFILE_DP)
        assertThat(TrailStatsLayout.of(300f, 250f, fontScale = 1f, presentation = walk).panelHeightDp).isEqualTo(125f)
    }

    @Test
    fun theLargeSizeGivesUpItsProfileThenRowsOfItsGridToLargerText() {
        val larger = TrailStatsLayout.of(300f, 320f, fontScale = 1.5f, presentation = walk)
        val largest = TrailStatsLayout.of(300f, 320f, fontScale = 2f, presentation = walk)

        assertThat(larger.profileHeightDp).isEqualTo(0f)
        assertThat(larger.gridCount).isEqualTo(6)
        assertThat(largest.panelHeightDp).isGreaterThan(141f)
        assertThat(largest.gridCount).isEqualTo(3)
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

        val layout = TrailStatsLayout.of(300f, 320f, fontScale = 1f, presentation = recording)

        assertThat(layout.gridColumns).isEqualTo(TrailStatsLayout.PROMINENT_GRID_COLUMNS)
        assertThat(layout.gridCount).isEqualTo(4)
        assertThat(layout.profileHeightDp).isEqualTo(0f)
    }
}
