package app.openhikes.feature.weather

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val HourSpacing = 8.dp
private val HourMinWidth = 44.dp
private val HourItemSpacing = 8.dp
private val HourIconSize = 28.dp
private val DayItemSpacing = 12.dp
private val DayIconSize = 24.dp
private val DayTemperatureMinWidth = 36.dp
private val DayRowMinHeight = 44.dp
private val DayCardVerticalPadding = 8.dp
private val RainDropSize = 12.dp

/** The coming hours side by side: the temperature, the sky with its chance of rain, and the hour. */
@Composable
internal fun WeatherHourlyCard(
    hours: List<WeatherHourSummary>,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit,
    modifier: Modifier = Modifier
) {
    val nowLabel = stringResource(R.string.weather_hour_now)
    val showsRain = hours.any { WeatherReadingFormatter.formatPrecipitationChance(it.precipitationChance) != null }
    WeatherCard(contentPadding = PaddingValues(), modifier = modifier) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(HourSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(WeatherContentPadding)
                .testTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY)
        ) {
            hours.forEach { hour ->
                val isNow = hour.isInProgress(nowEpochMillis)
                WeatherHourColumn(
                    hour = hour,
                    label = if (isNow) nowLabel else clock.formatHour(hour.epochMillis),
                    isNow = isNow,
                    showsRain = showsRain,
                    temperatureUnit = temperatureUnit
                )
            }
        }
    }
}

@Composable
private fun WeatherHourColumn(
    hour: WeatherHourSummary,
    label: String,
    isNow: Boolean,
    showsRain: Boolean,
    temperatureUnit: TemperatureUnit
) {
    val chance = WeatherReadingFormatter.formatPrecipitationChance(hour.precipitationChance)
    val spokenValue = withRainChance(
        spoken = WeatherReadingFormatter.formatTemperatureSpoken(hour.temperatureCelsius, temperatureUnit),
        chance = chance
    )
    val color = if (isNow) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val weight = if (isNow) FontWeight.Bold else FontWeight.Normal

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HourItemSpacing),
        modifier = Modifier
            .widthIn(min = HourMinWidth)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = spokenValue
            }
    ) {
        Text(
            text = WeatherReadingFormatter.formatTemperatureNarrow(hour.temperatureCelsius, temperatureUnit),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = weight,
            color = color,
            maxLines = 1
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            WeatherGlyph(icon = hour.icon, size = HourIconSize)
            // An hour without rain keeps the line, so every hour's label sits level.
            if (showsRain) WeatherRainChance(chance = chance)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = weight,
            color = color,
            maxLines = 1
        )
    }
}

/** The coming days, one plain row each: the day, its chance of rain, the sky, and its high and low. */
@Composable
internal fun WeatherDailyCard(
    days: List<WeatherDaySummary>,
    today: WeatherDaySummary?,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit,
    modifier: Modifier = Modifier
) {
    WeatherCard(
        contentPadding = PaddingValues(horizontal = WeatherContentPadding, vertical = DayCardVerticalPadding),
        modifier = modifier
    ) {
        days.forEach { day ->
            WeatherDayRow(
                day = day,
                isToday = today != null && day.epochMillis == today.epochMillis,
                clock = clock,
                temperatureUnit = temperatureUnit
            )
        }
    }
}

@Composable
private fun WeatherDayRow(
    day: WeatherDaySummary,
    isToday: Boolean,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit
) {
    val todayLabel = stringResource(R.string.weather_day_today)
    val spokenWeekday = clock.formatSpokenWeekday(day.epochMillis, isToday, todayLabel)
    val chance = WeatherReadingFormatter.formatPrecipitationChance(day.precipitationChance)
    val spokenValue = withRainChance(
        spoken = stringResource(
            R.string.weather_high_low_spoken,
            WeatherReadingFormatter.formatTemperatureSpoken(day.highTemperatureCelsius, temperatureUnit),
            WeatherReadingFormatter.formatTemperatureSpoken(day.lowTemperatureCelsius, temperatureUnit)
        ),
        chance = chance
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DayItemSpacing),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = DayRowMinHeight)
            .semantics(mergeDescendants = true) {
                contentDescription = spokenWeekday
                stateDescription = spokenValue
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_DAY)
    ) {
        // The chance of rain sits under the day, so the row still fits a phone at 200% text.
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = clock.formatWeekday(day.epochMillis, isToday, todayLabel),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (chance != null) WeatherRainChance(chance = chance)
        }
        WeatherGlyph(icon = day.icon, size = DayIconSize)
        WeatherDayTemperature(
            celsius = day.highTemperatureCelsius,
            color = MaterialTheme.colorScheme.onSurface,
            temperatureUnit = temperatureUnit
        )
        WeatherDayTemperature(
            celsius = day.lowTemperatureCelsius,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            temperatureUnit = temperatureUnit
        )
    }
}

@Composable
private fun WeatherDayTemperature(celsius: Double, color: Color, temperatureUnit: TemperatureUnit) {
    Text(
        text = WeatherReadingFormatter.formatTemperatureNarrow(celsius, temperatureUnit),
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = Modifier.widthIn(min = DayTemperatureMinWidth)
    )
}

/** A drop and the chance of rain, or an empty line of the same height where none is due. */
@Composable
private fun WeatherRainChance(chance: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (chance != null) {
            Icon(
                painter = painterResource(OpenHikesIcons.WaterDrop),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(RainDropSize)
            )
        }
        Text(
            text = chance.orEmpty(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
        )
    }
}

@Composable
private fun withRainChance(spoken: String, chance: String?): String =
    if (chance == null) spoken else stringResource(R.string.weather_precip_chance_spoken, spoken, chance)
