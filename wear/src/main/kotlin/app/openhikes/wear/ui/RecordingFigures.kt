package app.openhikes.wear.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.wear.compose.material3.LocalTextStyle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import app.openhikes.core.model.DistanceUnit
import app.openhikes.wear.R
import app.openhikes.wear.format.WatchFigureFormatter

/** The climb of the hike being recorded, or a dash while the watch has no heights to say it from. */
@Composable
internal fun ClimbFigure(climbMeters: Double?, unit: DistanceUnit) {
    val resources = LocalResources.current
    val name = stringResource(R.string.record_climb)
    CaptionedFigure(
        caption = name,
        spokenName = name,
        figure = climbMeters?.let { WatchFigureFormatter.climb(resources, it, unit) },
        spokenFigure = climbMeters?.let { WatchFigureFormatter.spokenClimb(resources, it, unit) },
        tag = WatchTestTags.RECORD_CLIMB
    )
}

/** The average speed of the hike being recorded, or a dash while it covered no ground. */
@Composable
internal fun AverageSpeedFigure(metersPerSecond: Double?, unit: DistanceUnit) {
    val resources = LocalResources.current
    CaptionedFigure(
        caption = stringResource(R.string.record_average_speed),
        spokenName = stringResource(R.string.record_average_speed_spoken),
        figure = metersPerSecond?.let { WatchFigureFormatter.speed(resources, it, unit) },
        spokenFigure = metersPerSecond?.let { WatchFigureFormatter.spokenSpeed(resources, it, unit) },
        tag = WatchTestTags.RECORD_AVERAGE_SPEED
    )
}

/** Has TalkBack read [spoken], a drawn figure's unit in full, instead of the text and its abbreviation. */
internal fun Modifier.readAs(spoken: String): Modifier = semantics { contentDescription = spoken }

/** A distance as it is drawn, which TalkBack reads in words. */
@Composable
internal fun DistanceText(
    meters: Double,
    unit: DistanceUnit,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current
) {
    val resources = LocalResources.current
    Text(
        text = WatchFigureFormatter.distance(resources, meters, unit),
        style = style,
        modifier = modifier.readAs(WatchFigureFormatter.spokenDistance(resources, meters, unit))
    )
}

/** A figure under its name, which TalkBack reads as one: the name in full, and the unit's whole name. */
@Composable
private fun CaptionedFigure(caption: String, spokenName: String, figure: String?, spokenFigure: String?, tag: String) {
    val spoken = spokenFigure ?: stringResource(R.string.record_figure_missing_spoken)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .watchListTextPadding()
            .testTag(tag)
            .semantics(mergeDescendants = true) { contentDescription = "$spokenName $spoken" }
    ) {
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Text(
            text = figure ?: stringResource(R.string.record_figure_missing),
            style = MaterialTheme.typography.titleMedium
        )
    }
}
