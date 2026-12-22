package app.openhikes.feature.weather

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherTemperatureColor
import app.openhikes.core.model.WeatherTemperatureSpan
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.testing.OpenHikesTestTags

private val HourlyColumnSpacing = 14.dp
private val HourlyColumnMinWidth = 46.dp
private val HourlyItemSpacing = 8.dp
private val HourlyVerticalPadding = 4.dp
private val DailyRowSpacing = 10.dp
private val DailyDayMinWidth = 58.dp
private val DailyGlyphMinWidth = 40.dp
private val DailyFigureMinWidth = 40.dp
private val RangeBarThickness = 5.dp
private val RangeBarMarkerRing = 2.dp
private const val RANGE_BAR_TRACK_ALPHA = 0.22f
private const val RANGE_BAR_RING_ALPHA = 0.44f

private data class DailyScaleContext(
    val todayLabel: String,
    val clock: WeatherForecastClock,
    val span: WeatherTemperatureSpan,
    val colorStops: Array<Pair<Float, Color>>,
    val temperatureUnit: TemperatureUnit,
    val palette: WeatherSkyPalette
)

private data class DayRowPresentation(
    val day: WeatherDaySummary,
    val weekdayText: String,
    val lowText: String,
    val highText: String,
    val extent: ClosedFloatingPointRange<Double>,
    val markerFraction: Double?,
    val colorStops: Array<Pair<Float, Color>>,
    val palette: WeatherSkyPalette
)

@Composable
internal fun WeatherHourlyCard(
    hours: List<WeatherHourSummary>,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val nowLabel = stringResource(R.string.weather_hour_now)
    WeatherCard(
        title = stringResource(R.string.weather_section_hourly),
        iconRes = OpenHikesIcons.Schedule,
        palette = palette,
        bleeds = true,
        modifier = modifier
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(HourlyColumnSpacing),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = WeatherCardPadding, vertical = HourlyVerticalPadding)
                .testTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY)
        ) {
            hours.forEach { hour ->
                WeatherHourColumn(
                    hour = hour,
                    label = if (hour.isInProgress(nowEpochMillis)) nowLabel else clock.formatHour(hour.epochMillis),
                    temperatureUnit = temperatureUnit,
                    palette = palette
                )
            }
        }
    }
}

@Composable
private fun WeatherHourColumn(
    hour: WeatherHourSummary,
    label: String,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette
) {
    val tempSpoken = WeatherReadingFormatter.formatTemperatureSpoken(hour.temperatureCelsius, temperatureUnit)
    val chance = WeatherReadingFormatter.formatPrecipitationChance(hour.precipitationChance)
    val spokenValue = if (chance != null) {
        stringResource(R.string.weather_precip_chance_spoken, tempSpoken, chance)
    } else {
        tempSpoken
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HourlyItemSpacing),
        modifier = Modifier
            .widthIn(min = HourlyColumnMinWidth)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = spokenValue
            }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText,
            maxLines = 1
        )
        WeatherGlyph(icon = hour.icon, precipitationChance = hour.precipitationChance, palette = palette)
        Text(
            text = WeatherReadingFormatter.formatTemperatureNarrow(hour.temperatureCelsius, temperatureUnit),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = palette.primaryText,
            maxLines = 1
        )
    }
}

@Composable
internal fun WeatherDailyCard(
    days: List<WeatherDaySummary>,
    today: WeatherDaySummary?,
    currentTemperatureCelsius: Double?,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val span = remember(days) { WeatherTemperatureSpan.fromDays(days) } ?: return
    val colorStops = remember(span) {
        WeatherTemperatureColor.stops(span).map { stop ->
            stop.location.toFloat() to stop.tint.toComposeColor()
        }.toTypedArray()
    }
    val context = DailyScaleContext(
        todayLabel = stringResource(R.string.weather_day_today),
        clock = clock,
        span = span,
        colorStops = colorStops,
        temperatureUnit = temperatureUnit,
        palette = palette
    )

    WeatherCard(
        title = stringResource(R.string.weather_section_daily),
        iconRes = OpenHikesIcons.CalendarToday,
        palette = palette,
        modifier = modifier
    ) {
        days.forEachIndexed { index, day ->
            if (index > 0) WeatherRule(palette = palette)
            val isToday = today != null && day.epochMillis == today.epochMillis
            WeatherDayRow(
                day = day,
                isToday = isToday,
                currentCelsius = if (isToday) currentTemperatureCelsius else null,
                context = context
            )
        }
    }
}

@Composable
private fun WeatherDayRow(
    day: WeatherDaySummary,
    isToday: Boolean,
    currentCelsius: Double?,
    context: DailyScaleContext
) {
    val spokenWeekday = context.clock.formatSpokenWeekday(day.epochMillis, isToday, context.todayLabel)
    val highSpoken = WeatherReadingFormatter.formatTemperatureSpoken(
        day.highTemperatureCelsius,
        context.temperatureUnit
    )
    val lowSpoken = WeatherReadingFormatter.formatTemperatureSpoken(day.lowTemperatureCelsius, context.temperatureUnit)
    val rangeSpoken = stringResource(R.string.weather_high_low_spoken, highSpoken, lowSpoken)
    val chance = WeatherReadingFormatter.formatPrecipitationChance(day.precipitationChance)
    val spokenValue = if (chance != null) {
        stringResource(R.string.weather_precip_chance_spoken, rangeSpoken, chance)
    } else {
        rangeSpoken
    }
    val presentation = DayRowPresentation(
        day = day,
        weekdayText = context.clock.formatWeekday(day.epochMillis, isToday, context.todayLabel),
        lowText = WeatherReadingFormatter.formatTemperatureNarrow(day.lowTemperatureCelsius, context.temperatureUnit),
        highText = WeatherReadingFormatter.formatTemperatureNarrow(day.highTemperatureCelsius, context.temperatureUnit),
        extent = context.span.extent(day.lowTemperatureCelsius, day.highTemperatureCelsius),
        markerFraction = currentCelsius?.let(context.span::fraction),
        colorStops = context.colorStops,
        palette = context.palette
    )
    val rowModifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = WeatherTouchTarget)
        .semantics(mergeDescendants = true) {
            contentDescription = spokenWeekday
            stateDescription = spokenValue
        }
        .testTag(OpenHikesTestTags.WEATHER_DETAIL_DAY)

    if (isLargeWeatherFontScale()) {
        WeatherDayRowLarge(presentation = presentation, modifier = rowModifier)
    } else {
        WeatherDayRowCompact(presentation = presentation, modifier = rowModifier)
    }
}

@Composable
private fun WeatherDayRowLarge(presentation: DayRowPresentation, modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(HourlyVerticalPadding),
        modifier = modifier.padding(vertical = WeatherRowVerticalPadding)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = presentation.weekdayText,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = presentation.palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            WeatherGlyph(
                icon = presentation.day.icon,
                precipitationChance = presentation.day.precipitationChance,
                palette = presentation.palette
            )
        }
        WeatherDayRangeStrip(presentation = presentation)
    }
}

@Composable
private fun WeatherDayRowCompact(presentation: DayRowPresentation, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DailyRowSpacing),
        modifier = modifier.padding(vertical = HourlyVerticalPadding)
    ) {
        Text(
            text = presentation.weekdayText,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = presentation.palette.primaryText,
            maxLines = 1,
            modifier = Modifier.widthIn(min = DailyDayMinWidth)
        )
        WeatherGlyph(
            icon = presentation.day.icon,
            precipitationChance = presentation.day.precipitationChance,
            palette = presentation.palette,
            modifier = Modifier.width(DailyGlyphMinWidth)
        )
        WeatherDayRangeStrip(presentation = presentation, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun WeatherDayRangeStrip(presentation: DayRowPresentation, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DailyRowSpacing),
        modifier = modifier
    ) {
        Text(
            text = presentation.lowText,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = presentation.palette.quietText,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = DailyFigureMinWidth)
        )
        WeatherRangeBar(
            extent = presentation.extent,
            markerFraction = presentation.markerFraction,
            colorStops = presentation.colorStops,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = presentation.highText,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = presentation.palette.primaryText,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = DailyFigureMinWidth)
        )
    }
}

@Composable
private fun WeatherRangeBar(
    extent: ClosedFloatingPointRange<Double>,
    markerFraction: Double?,
    colorStops: Array<Pair<Float, Color>>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .height(RangeBarThickness + RangeBarMarkerRing * 2)
    ) {
        val barHeight = RangeBarThickness.toPx()
        val barTop = (size.height - barHeight) / 2f
        val corner = CornerRadius(barHeight / 2f, barHeight / 2f)

        drawRoundRect(
            color = Color.Black.copy(alpha = RANGE_BAR_TRACK_ALPHA),
            topLeft = Offset(0f, barTop),
            size = Size(size.width, barHeight),
            cornerRadius = corner
        )

        val rawSpanWidth = (extent.endInclusive - extent.start).toFloat() * size.width
        val length = rawSpanWidth.coerceAtLeast(barHeight)
        val start = (extent.start.toFloat() * size.width).coerceAtMost((size.width - length).coerceAtLeast(0f))

        drawRoundRect(
            brush = Brush.horizontalGradient(
                colorStops = colorStops,
                startX = 0f,
                endX = size.width
            ),
            topLeft = Offset(start, barTop),
            size = Size(length, barHeight),
            cornerRadius = corner
        )

        if (markerFraction != null) {
            val inset = barHeight / 2f
            val centerX = (markerFraction.toFloat() * size.width)
                .coerceIn(start + inset, (start + length - inset).coerceAtLeast(start + inset))
            val radius = (barHeight + RangeBarMarkerRing.toPx()) / 2f
            val center = Offset(centerX, size.height / 2f)
            drawCircle(color = Color.White, radius = radius, center = center)
            drawCircle(
                color = Color.Black.copy(alpha = RANGE_BAR_RING_ALPHA),
                radius = radius,
                center = center,
                style = Stroke(width = RangeBarMarkerRing.toPx())
            )
        }
    }
}
