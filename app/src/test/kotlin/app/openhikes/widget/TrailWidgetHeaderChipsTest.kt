package app.openhikes.widget

import app.openhikes.core.model.SharedWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailWidgetMetricKind
import app.openhikes.core.model.TrailWidgetSizeClass
import app.openhikes.core.ui.format.FormattedTrailWidgetMetric
import app.openhikes.core.ui.format.TrailWidgetFooter
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrailWidgetHeaderChipsTest {
    /** Every character half as wide as the text is tall. */
    private val measure = TrailStatsTextMeasure { text, sizeDp, _ -> text.length * sizeDp / 2f }
    private val weather = SharedWeatherReading(
        temperatureCelsius = 14.0,
        capturedAtEpochMillis = 0L,
        subject = SharedWeatherReading.Subject.Hiker
    )
    private val chips = listOf(
        chip(TrailWidgetMetricKind.ASCENT, "420 m"),
        chip(TrailWidgetMetricKind.LENGTH, "8.4 km")
    )

    @Test
    fun everyChipStandsInAWidgetWithRoomForThem() {
        assertThat(shown(foot())).isEqualTo(chips)
        assertThat(shown(foot(), hasIndicator = true)).isEqualTo(chips)
        assertThat(shown(foot(sizeDp = SMALLEST_DP))).isEqualTo(chips)
    }

    @Test
    fun aChipThatWouldBeCutShortIsLeftOutWithTheOnesAfterIt() {
        assertThat(shown(foot(sizeDp = SMALLEST_DP, fontScale = 2f))).isEmpty()
        val longFirst = listOf(chip(TrailWidgetMetricKind.LENGTH, "x".repeat(40))) + chips
        assertThat(shown(foot(), metrics = longFirst)).isEmpty()
        // The recording's mark and the temperature take their share of the line.
        val tight = chip(TrailWidgetMetricKind.DISTANCE, "x".repeat(15))
        assertThat(shown(foot(), metrics = listOf(tight), reading = null)).containsExactly(tight)
        assertThat(shown(foot(), metrics = listOf(tight), hasIndicator = true)).isEmpty()
    }

    @Test
    fun theChipsStopWhereTheBottomLineBegins() {
        val short = listOf("1", "2", "3").map { chip(TrailWidgetMetricKind.POINTS, it) }
        val foot = foot(widthDp = 300f, sizeDp = SMALLEST_DP, fontScale = 2f)
        assertThat(shown(foot, metrics = short)).isEqualTo(short.take(1))
        assertThat(foot.headHeightDp).isAtLeast(TrailWidgetFoot.TRAILING_SP * 2f)
    }

    private fun shown(
        foot: TrailWidgetFoot,
        metrics: List<FormattedTrailWidgetMetric> = chips,
        reading: SharedWeatherReading? = weather,
        hasIndicator: Boolean = false
    ): List<FormattedTrailWidgetMetric> =
        foot.headerChips(metrics, reading, TemperatureUnit.CELSIUS, hasIndicator, measure)

    private fun foot(sizeDp: Float = COMPACT_DP, widthDp: Float = sizeDp, fontScale: Float = 1f) = TrailWidgetFoot.of(
        sizeClass = TrailWidgetSizeClass.COMPACT,
        widthDp = widthDp,
        heightDp = sizeDp,
        fontScale = fontScale,
        footer = TrailWidgetFooter(lead = TrailWidgetFooter.Lead.Words("40m left")),
        hasRibbon = true,
        measure = measure
    )

    private fun chip(kind: TrailWidgetMetricKind, value: String) = FormattedTrailWidgetMetric(
        kind = kind,
        value = value,
        spokenLabel = kind.name,
        accessibilityPhrase = value
    )

    private companion object {
        const val COMPACT_DP = 155f

        /** The least `trail_widget_info.xml` lets the widget be. */
        const val SMALLEST_DP = 110f
    }
}
