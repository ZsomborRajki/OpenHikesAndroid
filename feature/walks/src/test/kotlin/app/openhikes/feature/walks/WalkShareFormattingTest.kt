package app.openhikes.feature.walks

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WalkShareFigures
import app.openhikes.core.model.WalkShareLayout
import app.openhikes.core.model.WalkSharePoint
import app.openhikes.core.model.WalkShareSize
import app.openhikes.core.model.WalkShareStat
import app.openhikes.core.model.drawnCenter
import app.openhikes.core.ui.format.HikeMetricsFormatter
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WalkShareFormattingTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun sampleFigures(
        coveredMeters: Double = 5_000.0,
        walkedMeters: Double = coveredMeters,
        activeSeconds: Double = 3_600.0,
        ascentMeters: Double? = 420.0,
        descentMeters: Double? = 400.0,
        completion: Double = 0.5
    ): WalkShareFigures = WalkShareFigures(
        title = "Ridge Loop",
        coveredMeters = coveredMeters,
        walkedMeters = walkedMeters,
        activeSeconds = activeSeconds,
        ascentMeters = ascentMeters,
        descentMeters = descentMeters,
        completion = completion,
        startedAtEpochMillis = 1_750_000_000_000L
    )

    @Test
    fun formatsMetricsAndOmitsUnavailableFigures() {
        val us = Locale.US
        val full = sampleFigures()
        assertThat(WalkShareFormatting.formatValue(full, WalkShareStat.DISTANCE, DistanceUnit.METRIC, us))
            .isEqualTo("5.0 km")
        assertThat(WalkShareFormatting.formatValue(full, WalkShareStat.ASCENT, DistanceUnit.METRIC, us))
            .isEqualTo("420 m")
        assertThat(WalkShareFormatting.formatValue(full, WalkShareStat.SPEED, DistanceUnit.METRIC, us))
            .isEqualTo("5.0 km/h")
        assertThat(WalkShareFormatting.formatValue(full, WalkShareStat.TIME, DistanceUnit.METRIC, us))
            .isEqualTo("1h")

        val thereAndBack = sampleFigures(coveredMeters = 2_500.0, walkedMeters = 5_000.0)
        assertThat(WalkShareFormatting.formatValue(thereAndBack, WalkShareStat.DISTANCE, DistanceUnit.METRIC, us))
            .isEqualTo("2.5 km")
        assertThat(WalkShareFormatting.formatValue(thereAndBack, WalkShareStat.SPEED, DistanceUnit.METRIC, us))
            .isEqualTo("5.0 km/h")

        val noClimb = sampleFigures(ascentMeters = null, descentMeters = null, activeSeconds = 0.0)
        assertThat(WalkShareFormatting.formatValue(noClimb, WalkShareStat.ASCENT, DistanceUnit.METRIC, us)).isNull()
        assertThat(WalkShareFormatting.formatValue(noClimb, WalkShareStat.DESCENT, DistanceUnit.METRIC, us)).isNull()
        assertThat(WalkShareFormatting.formatValue(noClimb, WalkShareStat.TIME, DistanceUnit.METRIC, us)).isNull()
        assertThat(WalkShareFormatting.formatValue(noClimb, WalkShareStat.SPEED, DistanceUnit.METRIC, us)).isNull()
    }

    @Test
    fun completionRoundsIdenticallyToWalkSummary() {
        val figures = sampleFigures(completion = 0.625)
        val cardValue = WalkShareFormatting.formatValue(
            figures = figures,
            stat = WalkShareStat.COMPLETION,
            unit = DistanceUnit.METRIC,
            locale = Locale.US
        )
        assertThat(cardValue).isEqualTo("63%")
        assertThat(cardValue).isEqualTo(HikeMetricsFormatter.formatPercent(0.625, Locale.US))
    }

    @Test
    fun speedIsCaptionedShortAndNamedInFullWhileOthersMatch() {
        assertThat(context.getString(WalkShareFormatting.captionRes(WalkShareStat.SPEED))).isEqualTo("Avg Speed")
        assertThat(context.getString(WalkShareFormatting.fullNameRes(WalkShareStat.SPEED))).isEqualTo("Average Speed")
        for (stat in WalkShareStat.menuOrder) {
            if (stat != WalkShareStat.SPEED) {
                assertThat(context.getString(WalkShareFormatting.fullNameRes(stat)))
                    .isEqualTo(context.getString(WalkShareFormatting.captionRes(stat)))
            }
        }
    }

    @Test
    fun spokenSummaryReadsPrintedFiguresByFullNameAndOmitsMissingOnes() {
        val figures = sampleFigures(ascentMeters = null)
        val spoken = WalkShareFormatting.spokenSummary(
            title = "Ridge Loop",
            figures = figures,
            shown = listOf(WalkShareStat.DISTANCE, WalkShareStat.ASCENT, WalkShareStat.SPEED),
            showsDate = false,
            unit = DistanceUnit.METRIC,
            fullNameFor = { stat -> context.getString(WalkShareFormatting.fullNameRes(stat)) },
            locale = Locale.US,
            zoneId = ZoneId.of("UTC")
        )

        assertThat(spoken).isEqualTo("Ridge Loop, Distance 5.0 km, Average Speed 5.0 km/h")
        val withDate = WalkShareFormatting.spokenSummary(
            title = "Ridge Loop",
            figures = figures,
            shown = listOf(WalkShareStat.DISTANCE),
            showsDate = true,
            unit = DistanceUnit.METRIC,
            fullNameFor = { stat -> context.getString(WalkShareFormatting.fullNameRes(stat)) },
            locale = Locale.US,
            zoneId = ZoneId.of("UTC")
        )
        val date = WalkShareFormatting.dateText(figures, Locale.US, ZoneId.of("UTC"))
        assertThat(withDate).isEqualTo("Ridge Loop, $date, Distance 5.0 km")
    }

    @Test
    fun spokenPlacementNamesUsableNinthAndPercentScale() {
        val spoken = WalkShareFormatting.spokenPlacement(
            drawnCenter = WalkSharePoint(x = 60.0, y = 40.0),
            scale = 1.5,
            canvas = WalkShareSize(width = 400.0, height = 800.0),
            resources = context.resources
        )

        assertThat(spoken).startsWith("Top left")
        assertThat(spoken).contains("150%")
    }

    @Test
    fun wideBoxesAtEitherBottomAnchorAreReadAsBottom() {
        val canvas = WalkShareSize(300.0, 300.0)
        val box = WalkShareSize(240.0, 90.0)
        for (anchor in listOf(0.0, 1.0)) {
            val drawnCenter = WalkShareLayout.drawnCenter(WalkSharePoint(anchor, 1.0), box, canvas)
            val spoken = WalkShareFormatting.spokenPlacement(
                drawnCenter = drawnCenter,
                scale = 1.25,
                canvas = canvas,
                resources = context.resources
            )

            assertThat(spoken).isEqualTo("Bottom, at 125%")
        }
    }
}
