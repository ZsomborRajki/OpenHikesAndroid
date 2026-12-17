package app.openhikes.feature.hikes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.LibraryDistanceHighlight
import app.openhikes.core.model.LibraryDistanceHighlight.Standing
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val HighlightCardCornerRadius = 20.dp
private val HighlightCardPadding = 16.dp
private val HighlightSpacing = 14.dp
private val HighlightBarHeight = 14.dp
private val HighlightBarCornerRadius = 4.dp

/** A year with nothing walked by this day still has a bar to be seen. */
private val HighlightBarMinimumWidth = 6.dp

/** One year of the highlight: the year's name, its distance, and its share of the longer bar. */
@Immutable
internal data class HighlightYear(val name: String, val meters: Double, val share: Double)

/**
 * *Highlights*: this year so far against last year by this day, said in a sentence and drawn as
 * two bars in the month chart's colors, each named for its year beside its figure. The standing
 * is the sentence's own words, never the bars' color, and TalkBack hears the card as one
 * sentence that carries both distances.
 */
@Composable
internal fun LibraryDistanceHighlightCard(
    highlight: LibraryDistanceHighlight,
    thisYear: HighlightYear,
    lastYear: HighlightYear,
    distanceUnit: DistanceUnit,
    modifier: Modifier = Modifier
) {
    val colors = monthChartColors()
    val thisYearFigure = HikeMetricsFormatter.formatDistance(thisYear.meters, distanceUnit)
    val lastYearFigure = HikeMetricsFormatter.formatDistance(lastYear.meters, distanceUnit)
    // Between 1 and 2 km or mi, more than 5 % apart can still round to one figure: "1.1 km"
    // over "1.1 km" is never called farther or not as far.
    val standing = if (thisYearFigure == lastYearFigure) Standing.LEVEL else highlight.standing
    // The written figures, as the month chart's readout speaks them: the spoken formatter's unit
    // words are English, and the sentence around them is in the hiker's language.
    val spoken = stringResource(standing.spokenSentence(), thisYearFigure, lastYearFigure)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(HighlightCardCornerRadius),
        modifier = modifier
            .fillMaxWidth()
            .testTag(OpenHikesTestTags.LIBRARY_TOTALS_HIGHLIGHT)
            .clearAndSetSemantics { contentDescription = spoken }
    ) {
        Column(
            modifier = Modifier.padding(HighlightCardPadding),
            verticalArrangement = Arrangement.spacedBy(HighlightSpacing)
        ) {
            Text(
                text = stringResource(standing.sentence()),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            HighlightBar(figure = thisYearFigure, year = thisYear, color = colors.currentYear, isPrimary = true)
            HighlightBar(figure = lastYearFigure, year = lastYear, color = colors.previousYear, isPrimary = false)
        }
    }
}

/** Three sentences, not one with a word swapped in: "farther" and "not as far" are not one word's forms. */
private fun Standing.sentence(): Int = when (this) {
    Standing.AHEAD -> R.string.library_totals_highlight_ahead
    Standing.BEHIND -> R.string.library_totals_highlight_behind
    Standing.LEVEL -> R.string.library_totals_highlight_level
}

private fun Standing.spokenSentence(): Int = when (this) {
    Standing.AHEAD -> R.string.library_totals_highlight_ahead_description
    Standing.BEHIND -> R.string.library_totals_highlight_behind_description
    Standing.LEVEL -> R.string.library_totals_highlight_level_description
}

@Composable
private fun HighlightBar(figure: String, year: HighlightYear, color: Color, isPrimary: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = directionIsolated(figure),
                style = if (isPrimary) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = year.name,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(HighlightBarHeight)
        ) {
            val width = (maxWidth * year.share.toFloat())
                .coerceAtLeast(HighlightBarMinimumWidth)
                .coerceAtMost(maxWidth)
            Box(
                modifier = Modifier
                    .width(width)
                    .height(HighlightBarHeight)
                    .background(color, RoundedCornerShape(HighlightBarCornerRadius))
            )
        }
    }
}
