package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val LineSpacing = 4.dp
private val TemperatureIconSpacing = 12.dp
private val CurrentIconSize = 56.dp

/**
 * The weather now, centered under the place's name: the temperature beside the sky's icon, what the
 * sky is doing and what it feels like, then the day's high and low.
 */
@Composable
internal fun WeatherCurrentConditions(
    snapshot: WeatherSnapshot,
    placeName: String?,
    today: WeatherDaySummary?,
    temperatureUnit: TemperatureUnit,
    modifier: Modifier = Modifier
) {
    val spokenLabel = if (placeName != null) {
        stringResource(R.string.weather_conditions_place_label, placeName)
    } else {
        stringResource(R.string.weather_conditions_here_label)
    }
    val condition = stringResource(WeatherPresentationMapper.conditionStringRes(snapshot.conditionCode))
    val feelsLike = snapshot.conditions.apparentTemperatureCelsius?.takeIf { it.isFinite() }
    val narrow = { celsius: Double -> WeatherReadingFormatter.formatTemperatureNarrow(celsius, temperatureUnit) }
    val spoken = { celsius: Double -> WeatherReadingFormatter.formatTemperatureSpoken(celsius, temperatureUnit) }
    val spokenValue = listOfNotNull(
        spoken(snapshot.temperatureCelsius),
        conditionLine(condition, feelsLike?.let(spoken)),
        today?.let {
            stringResource(
                R.string.weather_high_low_spoken,
                spoken(it.highTemperatureCelsius),
                spoken(it.lowTemperatureCelsius)
            )
        }
    ).joinToString(", ")

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LineSpacing),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = spokenLabel
                stateDescription = spokenValue
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
    ) {
        // Wraps the icon under a long reading in large text on a narrow side panel.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(TemperatureIconSpacing, Alignment.CenterHorizontally),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = narrow(snapshot.temperatureCelsius),
                style = MaterialTheme.typography.displayLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            snapshot.icon?.let { WeatherGlyph(icon = it, size = CurrentIconSize) }
        }
        CurrentConditionsLine(text = conditionLine(condition, feelsLike?.let(narrow)))
        today?.let {
            CurrentConditionsLine(
                text = stringResource(
                    R.string.weather_high_low_short,
                    narrow(it.highTemperatureCelsius),
                    narrow(it.lowTemperatureCelsius)
                )
            )
        }
    }
}

/** “Cloudy · Feels like 3°”, or the sky alone where the forecast has no apparent temperature. */
@Composable
private fun conditionLine(condition: String, feelsLike: String?): String = if (feelsLike == null) {
    condition
} else {
    stringResource(
        R.string.weather_condition_feels_like,
        condition,
        stringResource(R.string.weather_feels_like),
        feelsLike
    )
}

@Composable
private fun CurrentConditionsLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
}
