package app.openhikes.widget

import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFooter
import com.google.common.truth.Truth.assertThat
import org.junit.Test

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
        assertThat(bare.lineInsetDp).isEqualTo(28f)
        assertThat(ribbon.lineInsetDp).isEqualTo(28f)
    }

    @Test
    fun theBottomLineStandsClearOfTheRibbonAndTheTrailsLineClearOfBoth() {
        val foot = foot(walk)
        assertThat(foot.bottomPaddingDp).isEqualTo(20)
        // The ribbon and its gap, the line of words, then twice the stroke.
        assertThat(foot.lineInsetDp).isEqualTo(46f)

        val bar = foot(walk, hasRibbon = false, hasBar = true)
        assertThat(bar.bottomPaddingDp).isEqualTo(TrailWidgetSizeClass.COMPACT.paddingDp)
        assertThat(bar.lineInsetDp).isEqualTo(45f)
    }

    @Test
    fun theTrailsLineKeepsRoomHoweverTallTheWordsAreSet() {
        val foot = foot(walk, fontScale = 3f)
        assertThat(foot.lineInsetDp).isWithin(0.01f).of(COMPACT_DP * 0.375f)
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
        assertThat(foot(walk).showsMetric).isFalse()
    }

    private fun foot(
        footer: TrailWidgetFooter?,
        widthDp: Float = COMPACT_DP,
        fontScale: Float = 1f,
        hasRibbon: Boolean = true,
        hasBar: Boolean = false
    ) = TrailWidgetFoot.of(
        sizeClass = TrailWidgetSizeClass.COMPACT,
        widthDp = widthDp,
        heightDp = COMPACT_DP,
        fontScale = fontScale,
        footer = footer,
        hasRibbon = hasRibbon,
        hasBar = hasBar,
        measure = measure
    )

    private companion object {
        const val COMPACT_DP = 155f
    }
}
