package app.openhikes.widget

import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFooter
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailWidgetFootTest {
    /** Every character half as wide as the text is tall. */
    private val measure = TrailStatsTextMeasure { text, sizeDp, _ -> text.length * sizeDp / 2f }

    private val walk = TrailWidgetFooter(
        lead = TrailWidgetFooter.Lead.Words("40m left"),
        arrival = TrailWidgetFooter.Arrival(words = "arrive about 16:40", time = "16:40")
    )

    private val recording = TrailWidgetFooter(
        lead = TrailWidgetFooter.Lead.Clock(0L),
        metric = FormattedTrailWidgetMetric(
            kind = TrailWidgetMetricKind.AVERAGE_SPEED,
            value = "4.9 km/h",
            spokenLabel = "Average speed",
            accessibilityPhrase = "Average speed 4.9 kilometers per hour"
        )
    )

    @Test
    fun anIdleTrailStandsOnItsRibbonAloneAndARouteWithNoHeightsOnNothing() {
        val ribbon = foot(footer = null)
        assertThat(ribbon.ribbonHeightDp).isEqualTo(16)
        assertThat(ribbon.arrival).isNull()

        val bare = foot(footer = null, hasRibbon = false)
        assertThat(bare.ribbonHeightDp).isEqualTo(0)
        assertThat(bare.bottomPaddingDp).isEqualTo(TrailWidgetSizeClass.COMPACT.paddingDp)
        // The trail's line keeps the place it has beside the sides.
        for (foot in listOf(bare, ribbon)) {
            assertThat(foot.lineTopInsetDp).isEqualTo(28f)
            assertThat(foot.lineBottomInsetDp).isEqualTo(28f)
        }
    }

    @Test
    fun theBottomLineStandsClearOfTheRibbonAndTheTrailsLineClearOfBoth() {
        val foot = foot(walk)
        assertThat(foot.bottomPaddingDp).isEqualTo(20)
        // The ribbon and its gap, the line of words, then twice the stroke.
        assertThat(foot.lineBottomInsetDp).isEqualTo(46f)
        assertThat(foot.lineTopInsetDp).isEqualTo(46f)

        val bar = foot(walk, hasRibbon = false, hasBar = true)
        assertThat(bar.bottomPaddingDp).isEqualTo(TrailWidgetSizeClass.COMPACT.paddingDp)
        assertThat(bar.lineBottomInsetDp).isEqualTo(45f)
        assertThat(bar.lineTopInsetDp).isEqualTo(45f)
    }

    @Test
    fun theTrailsLineStaysClearOfTheWordsInTheSmallestWidgetAtTheLargestText() {
        for (fontScale in listOf(1f, 2f)) {
            val foot = foot(walk, widthDp = SMALLEST_DP, heightDp = SMALLEST_DP, fontScale = fontScale)
            val wordsDp = maxOf(20f, TrailWidgetFoot.LEAD_SP * fontScale * 1.35f)
            assertThat(foot.lineBottomInsetDp).isWithin(0.01f).of(foot.bottomPaddingDp + wordsDp + 6f)
            // It takes its room from the head, and no more than the sides leave it.
            assertThat(foot.lineTopInsetDp).isLessThan(foot.lineBottomInsetDp)
            assertThat(foot.lineTopInsetDp).isAtLeast(28f)
            assertThat(SMALLEST_DP - foot.lineTopInsetDp - foot.lineBottomInsetDp).isGreaterThan(20f)
        }
    }

    @Test
    fun mapCreditsLeaveTheRouteClearOfTheClockOrRibbonAndLargeText() {
        val credit = MapAttribution.forMapPictures.compactText
        for (size in listOf(SMALLEST_DP, COMPACT_DP)) {
            for (footer in listOf(null, walk, recording)) {
                val mapped = foot(footer, size, size, fontScale = 2f, hasRibbon = footer != recording)
                    .withCredit(size, size, credit, measure)
                assertThat(mapped.creditHeightDp).isGreaterThan(TrailWidgetFoot.CREDIT_ONE_LINE_DP)
                assertThat(mapped.bottomPaddingDp).isAtLeast(mapped.creditHeightDp)
                assertThat(mapped.lineTopInsetDp + mapped.lineBottomInsetDp).isAtMost(size - 20f)
                assertThat(mapped.headHeightDp + mapped.sizeClass.paddingDp).isAtMost(mapped.lineTopInsetDp)
                if (footer == walk) {
                    assertThat(mapped.showsTemperature).isEqualTo(size == COMPACT_DP)
                    assertThat(mapped.headHeightDp).isLessThan(2 * mapped.chipHeightDp)
                    assertThat(mapped.bottomPaddingDp).isEqualTo(
                        mapped.ribbonHeightDp + mapped.creditHeightDp + TrailWidgetFoot.SPACING_DP
                    )
                }
            }
        }
        val wide = foot(walk, widthDp = 300f).withCredit(300f, COMPACT_DP, credit, measure)
        assertThat(wide.creditHeightDp).isEqualTo(TrailWidgetFoot.CREDIT_ONE_LINE_DP)
    }

    @Test
    fun theArrivalGivesUpItsWordsThenItsPlaceBeforeTheLeadShrinks() {
        assertThat(foot(walk, widthDp = 300f).arrival).isEqualTo(TrailWidgetFoot.ArrivalForm.WORDS)
        assertThat(foot(walk).arrival).isEqualTo(TrailWidgetFoot.ArrivalForm.TIME)
        assertThat(foot(walk).leadSp).isEqualTo(TrailWidgetFoot.LEAD_SP)

        val large = foot(walk, fontScale = 2f)
        assertThat(large.arrival).isNull()
        assertThat(large.leadSp).isEqualTo(TrailWidgetFoot.LEAD_SP)

        val long = foot(walk.copy(lead = TrailWidgetFooter.Lead.Words("a rather long time left")))
        assertThat(long.arrival).isNull()
        assertThat(long.leadSp).isLessThan(TrailWidgetFoot.LEAD_SP)
        assertThat(long.leadSp).isAtLeast(TrailWidgetFoot.LEAD_SP * 0.7f)
    }

    @Test
    fun aPausedWalksGlyphTakesItsShareOfTheLine() {
        val tight = walk.copy(lead = TrailWidgetFooter.Lead.Words("x".repeat(12)))
        assertThat(foot(tight).arrival).isEqualTo(TrailWidgetFoot.ArrivalForm.TIME)
        assertThat(foot(tight.copy(isPaused = true)).arrival).isNull()
    }

    @Test
    fun aRecordingGivesUpItsChipBeforeItsClock() {
        assertThat(foot(recording, hasRibbon = false).showsMetric).isTrue()
        val large = foot(recording, hasRibbon = false, fontScale = 2f)
        assertThat(large.showsMetric).isFalse()
        assertThat(large.leadSp).isEqualTo(TrailWidgetFoot.LEAD_SP)
        // Nor is there room for both in the smallest widget the launcher may place.
        val smallest = foot(recording, widthDp = SMALLEST_DP, hasRibbon = false)
        assertThat(smallest.showsMetric).isFalse()
        assertThat(smallest.leadSp).isEqualTo(TrailWidgetFoot.LEAD_SP)
        assertThat(foot(walk).showsMetric).isFalse()
    }

    private fun foot(
        footer: TrailWidgetFooter?,
        widthDp: Float = COMPACT_DP,
        heightDp: Float = COMPACT_DP,
        fontScale: Float = 1f,
        hasRibbon: Boolean = true,
        hasBar: Boolean = false
    ) = TrailWidgetFoot.of(
        sizeClass = TrailWidgetSizeClass.COMPACT,
        widthDp = widthDp,
        heightDp = heightDp,
        fontScale = fontScale,
        footer = footer,
        hasRibbon = hasRibbon,
        hasBar = hasBar,
        measure = measure
    )

    private companion object {
        const val COMPACT_DP = 155f

        /** The least `trail_widget_info.xml` lets the widget be. */
        const val SMALLEST_DP = 110f
    }
}
