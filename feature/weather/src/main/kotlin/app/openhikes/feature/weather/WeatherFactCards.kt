package app.openhikes.feature.weather

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.testing.OpenHikesTestTags

/** One fact on a card of its own: a small label, the [value] under it, and an optional [detail] line. */
@Composable
private fun WeatherFactCard(
    label: String,
    value: String?,
    testTag: String,
    modifier: Modifier = Modifier,
    detail: String? = null
) {
    WeatherCard(
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag(testTag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (value != null) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        if (detail != null) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** How hard the wind blows, from where, and its gusts. Shows nothing where none of them is known. */
@Composable
internal fun WeatherWindCard(wind: WeatherWind, distanceUnit: DistanceUnit, modifier: Modifier = Modifier) {
    val words = rememberFormatterWords()
    val value = WeatherReadingFormatter.formatWindSpoken(wind, distanceUnit, words) ?: return
    WeatherFactCard(
        label = stringResource(R.string.weather_section_wind),
        value = value,
        testTag = OpenHikesTestTags.WEATHER_DETAIL_WIND,
        modifier = modifier
    )
}

/** How strong the sun gets, in figure and word. */
@Composable
internal fun WeatherUvCard(uvIndex: WeatherUvIndex, modifier: Modifier = Modifier) {
    WeatherFactCard(
        label = stringResource(R.string.weather_uv_label),
        value = WeatherReadingFormatter.formatUvIndex(uvIndex, rememberFormatterWords()),
        testTag = OpenHikesTestTags.WEATHER_DETAIL_UV,
        modifier = modifier
    )
}

/** How far the hiker can see, which fog or cloud on a ridge cuts to a few hundred meters. */
@Composable
internal fun WeatherVisibilityCard(meters: Double, distanceUnit: DistanceUnit, modifier: Modifier = Modifier) {
    WeatherFactCard(
        label = stringResource(R.string.weather_visibility_label),
        value = WeatherReadingFormatter.formatVisibility(meters, distanceUnit),
        testTag = OpenHikesTestTags.WEATHER_DETAIL_VISIBILITY,
        modifier = modifier
    )
}

/**
 * The walking light left until dusk, with the day's sun times under it. A day with no dusk, or whose
 * dusk has passed, keeps the sun times alone.
 */
@Composable
internal fun WeatherDaylightCard(
    daylight: WeatherDaylight,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    modifier: Modifier = Modifier
) {
    val remainingSeconds = daylight.remainingLightSeconds(nowEpochMillis)
    val times = listOfNotNull(
        daylight.sunriseEpochMillis?.let { stringResource(R.string.weather_sunrise_label) to it },
        daylight.sunsetEpochMillis?.let { stringResource(R.string.weather_sunset_label) to it },
        daylight.civilDuskEpochMillis?.let { stringResource(R.string.weather_light_until_label) to it }
    ).map { (label, epochMillis) ->
        stringResource(R.string.weather_label_value, label, clock.formatTime(epochMillis))
    }
    WeatherFactCard(
        label = stringResource(
            if (remainingSeconds != null) R.string.weather_light_remaining_label else R.string.weather_section_daylight
        ),
        value = remainingSeconds?.let { WeatherReadingFormatter.formatRemainingLight(it) },
        testTag = OpenHikesTestTags.WEATHER_DETAIL_DAYLIGHT,
        detail = times.joinToString(TIME_SEPARATOR),
        modifier = modifier
    )
}

/** What the weather service said when no warning stands: none, no service here, or no answer yet. */
@Composable
internal fun WeatherWarningsStatusCard(alerts: WeatherAlerts?, modifier: Modifier = Modifier) {
    val (valueRes, testTag) = when (alerts) {
        is WeatherAlerts.Active -> return
        WeatherAlerts.Clear -> R.string.weather_warnings_none to OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR
        WeatherAlerts.Unavailable ->
            R.string.weather_warnings_not_reported to OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE
        null -> R.string.weather_warnings_not_checked to OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED
    }
    WeatherFactCard(
        label = stringResource(R.string.weather_warnings_row_label),
        value = stringResource(valueRes),
        testTag = testTag,
        detail = if (alerts == WeatherAlerts.Unavailable) {
            stringResource(R.string.weather_warnings_unavailable_note)
        } else {
            null
        },
        modifier = modifier
    )
}

private const val TIME_SEPARATOR = " · "
