package app.openhikes.feature.weather

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherSunPath
import app.openhikes.core.model.WeatherWind
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.format.WeatherWords
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private val CompassSize = 116.dp
private val SunArcWidth = 132.dp
private val SunArcHeight = 64.dp
private val SunRadius = 5.dp
private val SunGlowRadius = 9.dp
private val SunLineWidth = 2.5.dp
private const val SUN_GLOW_ALPHA = 0.35f
private const val SUN_LIT_ALPHA = 0.95f
private const val SUN_UNLIT_ALPHA = 0.30f
private const val SUN_HORIZON_ALPHA = 0.45f
private const val SUN_STEP_PX = 2f
private const val FULL_TURN_RAD = (2.0 * PI).toFloat()

private object CompassSpec {
    const val TICK_COUNT = 72
    const val MAJOR_EVERY = 6
    const val CARDINAL_COUNT = 4
    const val CARDINAL_STEP_DEGREES = 90.0
    const val HALF_TURN_DEGREES = 180.0
    const val DEGREES_TO_RADIANS = PI / 180.0
    const val MINOR_ALPHA = 0.30f
    const val MAJOR_ALPHA = 0.75f
    const val LETTER_RADIUS_FRACTION = 0.68f
    const val HUB_RADIUS_FRACTION = 0.46f
    val tickLength = 7.dp
    val majorWidth = 1.5.dp
    val minorWidth = 1.dp
    val arrowWidth = 2.5.dp
    val headLength = 9.dp
    val headHalfWidth = 5.dp
    val tailRadius = 3.5.dp
    val figureFontSize = 20.sp
    val unitFontSize = 11.sp
    val cardinalFontSize = 10.sp
}

@Composable
internal fun WeatherWindCard(
    wind: WeatherWind,
    distanceUnit: DistanceUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val windLabel = stringResource(R.string.weather_section_wind)
    val words = rememberFormatterWords()
    val speedMeters = wind.speedMetersPerSecond?.takeIf { it.isFinite() }
    val gustMeters = wind.gustMetersPerSecond?.takeIf { it.isFinite() }
    val rows = listOfNotNull(
        speedMeters?.let {
            WeatherRowItem(
                tag = "weather-detail-wind-speed",
                label = stringResource(R.string.weather_wind_speed_label),
                value = WeatherReadingFormatter.formatWindSpeed(it, distanceUnit)
            )
        },
        gustMeters?.let {
            WeatherRowItem(
                tag = "weather-detail-wind-gusts",
                label = stringResource(R.string.weather_wind_gusts_label),
                value = WeatherReadingFormatter.formatWindSpeed(it, distanceUnit)
            )
        },
        WeatherReadingFormatter.windBearing(wind.directionDegrees, words)?.let { bearing ->
            WeatherRowItem(
                tag = "weather-detail-wind-direction",
                label = stringResource(R.string.weather_wind_direction_label),
                value = bearing
            )
        }
    )
    if (rows.isEmpty()) return

    val spokenWind = WeatherReadingFormatter.formatWindSpoken(wind, distanceUnit, words)
    WeatherCard(
        title = windLabel,
        iconRes = OpenHikesIcons.Air,
        palette = palette,
        modifier = modifier
            .semantics(mergeDescendants = true) {
                contentDescription = windLabel
                spokenWind?.let { stateDescription = it }
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_WIND)
    ) {
        if (speedMeters != null) {
            WeatherBeside(
                leading = { WeatherRows(rows = rows, palette = palette) },
                trailing = { WeatherCompass(wind, distanceUnit, palette, Modifier.size(CompassSize)) }
            )
        } else {
            WeatherRows(rows = rows, palette = palette)
        }
    }
}

@Composable
private fun WeatherCompass(
    wind: WeatherWind,
    distanceUnit: DistanceUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val parts = WeatherReadingFormatter.windSpeedParts(wind.speedMetersPerSecond, distanceUnit)
    val textMeasurer = rememberTextMeasurer()
    val words = rememberFormatterWords()
    val cardinalStyle = remember(palette.quietText) {
        TextStyle(
            color = palette.quietText,
            fontSize = CompassSpec.cardinalFontSize,
            fontWeight = FontWeight.Bold
        )
    }

    Box(contentAlignment = Alignment.Center, modifier = modifier) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val radius = min(size.width, size.height) / 2f
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCompassTicks(center, radius)
            drawCompassLetters(center, radius, textMeasurer, cardinalStyle, words)
            val direction = wind.directionDegrees
            if (direction != null && direction.isFinite()) {
                drawWindArrow(center, radius, direction)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = parts.figure,
                fontSize = CompassSpec.figureFontSize,
                fontWeight = FontWeight.Bold,
                color = palette.primaryText,
                maxLines = 1
            )
            if (parts.unit.isNotEmpty()) {
                Text(
                    text = parts.unit,
                    fontSize = CompassSpec.unitFontSize,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.quietText,
                    maxLines = 1
                )
            }
        }
    }
}

private fun compassPoint(center: Offset, degrees: Double, distance: Float): Offset {
    val radians = degrees * CompassSpec.DEGREES_TO_RADIANS
    return Offset(
        x = center.x + (sin(radians) * distance).toFloat(),
        y = center.y - (cos(radians) * distance).toFloat()
    )
}

private fun DrawScope.drawCompassTicks(center: Offset, radius: Float) {
    val tickLengthPx = CompassSpec.tickLength.toPx()
    val majorStroke = CompassSpec.majorWidth.toPx()
    val minorStroke = CompassSpec.minorWidth.toPx()
    val stepDegrees = CompassSpec.CARDINAL_STEP_DEGREES * CompassSpec.CARDINAL_COUNT / CompassSpec.TICK_COUNT
    for (index in 0 until CompassSpec.TICK_COUNT) {
        val degrees = index * stepDegrees
        val isMajor = index % CompassSpec.MAJOR_EVERY == 0
        drawLine(
            color = Color.White.copy(alpha = if (isMajor) CompassSpec.MAJOR_ALPHA else CompassSpec.MINOR_ALPHA),
            start = compassPoint(center, degrees, radius - tickLengthPx),
            end = compassPoint(center, degrees, radius),
            strokeWidth = if (isMajor) majorStroke else minorStroke
        )
    }
}

private fun DrawScope.drawCompassLetters(
    center: Offset,
    radius: Float,
    textMeasurer: androidx.compose.ui.text.TextMeasurer,
    style: TextStyle,
    words: WeatherWords
) {
    for (quarter in 0 until CompassSpec.CARDINAL_COUNT) {
        val degrees = quarter * CompassSpec.CARDINAL_STEP_DEGREES
        val label = WeatherReadingFormatter.windDirection(degrees, words) ?: continue
        val measured = textMeasurer.measure(label, style)
        val anchor = compassPoint(center, degrees, radius * CompassSpec.LETTER_RADIUS_FRACTION)
        drawText(
            textLayoutResult = measured,
            topLeft = Offset(
                x = anchor.x - measured.size.width / 2f,
                y = anchor.y - measured.size.height / 2f
            )
        )
    }
}

private fun DrawScope.drawWindArrow(center: Offset, radius: Float, fromDegrees: Double) {
    val toDegrees = fromDegrees + CompassSpec.HALF_TURN_DEGREES
    val hub = radius * CompassSpec.HUB_RADIUS_FRACTION
    val tailRadiusPx = CompassSpec.tailRadius.toPx()
    val arrowWidthPx = CompassSpec.arrowWidth.toPx()
    val headLengthPx = CompassSpec.headLength.toPx()
    val headHalfWidthPx = CompassSpec.headHalfWidth.toPx()

    val tailCenter = compassPoint(center, fromDegrees, radius - tailRadiusPx)
    val tip = compassPoint(center, toDegrees, radius)
    val neck = compassPoint(center, toDegrees, radius - headLengthPx)

    drawLine(
        color = Color.White,
        start = compassPoint(center, fromDegrees, radius - tailRadiusPx * 2f),
        end = compassPoint(center, fromDegrees, hub),
        strokeWidth = arrowWidthPx,
        cap = StrokeCap.Round
    )
    drawLine(
        color = Color.White,
        start = compassPoint(center, toDegrees, hub),
        end = neck,
        strokeWidth = arrowWidthPx,
        cap = StrokeCap.Round
    )
    drawCircle(
        color = Color.White,
        radius = tailRadiusPx,
        center = tailCenter,
        style = Stroke(width = arrowWidthPx)
    )

    val across = toDegrees + CompassSpec.CARDINAL_STEP_DEGREES
    val leftWing = compassPoint(neck, across, headHalfWidthPx)
    val rightWing = compassPoint(neck, across, -headHalfWidthPx)
    val headPath = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo(leftWing.x, leftWing.y)
        lineTo(rightWing.x, rightWing.y)
        close()
    }
    drawPath(headPath, color = Color.White)
}

@Composable
internal fun WeatherDaylightCard(
    daylight: WeatherDaylight,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val path = remember(daylight) { WeatherSunPath.from(daylight) }
    val remainingSeconds = daylight.remainingLightSeconds(nowEpochMillis)
    val sunriseLabel = stringResource(R.string.weather_sunrise_label)
    val sunsetLabel = stringResource(R.string.weather_sunset_label)
    val lightUntilLabel = stringResource(R.string.weather_light_until_label)

    val rows = buildList {
        daylight.sunriseEpochMillis?.let {
            add(WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_SUNRISE, sunriseLabel, clock.formatTime(it)))
        }
        daylight.sunsetEpochMillis?.let {
            add(WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_SUNSET, sunsetLabel, clock.formatTime(it)))
        }
        daylight.civilDuskEpochMillis?.let {
            add(WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_LIGHT_UNTIL, lightUntilLabel, clock.formatTime(it)))
        }
    }

    WeatherCard(
        title = stringResource(R.string.weather_section_daylight),
        iconRes = OpenHikesIcons.WbTwilight,
        palette = palette,
        modifier = modifier
    ) {
        if (remainingSeconds != null) {
            WeatherBeside(
                leading = { LightRemainingHeadline(remainingSeconds = remainingSeconds, palette = palette) },
                trailing = {
                    if (path != null) {
                        WeatherSunArc(
                            path = path,
                            nowEpochMillis = nowEpochMillis,
                            modifier = Modifier.size(width = SunArcWidth, height = SunArcHeight)
                        )
                    }
                },
                modifier = Modifier.padding(bottom = WeatherRowVerticalPadding)
            )
            WeatherRule(palette = palette)
        } else if (path != null) {
            WeatherSunArc(
                path = path,
                nowEpochMillis = nowEpochMillis,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SunArcHeight)
                    .padding(bottom = WeatherRowVerticalPadding)
            )
            WeatherRule(palette = palette)
        }
        WeatherRows(rows = rows, palette = palette)
    }
}

@Composable
private fun LightRemainingHeadline(remainingSeconds: Long, palette: WeatherSkyPalette) {
    val valueText = WeatherReadingFormatter.formatRemainingLight(remainingSeconds)
    val labelText = stringResource(R.string.weather_light_remaining_label)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = labelText
                stateDescription = valueText
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_LIGHT_REMAINING)
    ) {
        Text(
            text = valueText,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Medium,
            color = palette.primaryText,
            maxLines = 1
        )
        Text(
            text = labelText,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.quietText
        )
    }
}

@Composable
private fun WeatherSunArc(path: WeatherSunPath, nowEpochMillis: Long, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val glowRadiusPx = SunGlowRadius.toPx()
        val sunRadiusPx = SunRadius.toPx()
        val lineWidthPx = SunLineWidth.toPx()
        val middle = size.height / 2f
        val amplitude = (middle - glowRadiusPx).coerceAtLeast(1f)
        val horizonY = middle - (path.horizon.toFloat() * amplitude)
        val curve = buildSunCurve(width = size.width, middle = middle, amplitude = amplitude)

        clipRect(left = 0f, top = 0f, right = size.width, bottom = horizonY) {
            drawPath(
                path = curve,
                color = Color.White.copy(alpha = SUN_LIT_ALPHA),
                style = Stroke(width = lineWidthPx, cap = StrokeCap.Round)
            )
        }
        clipRect(left = 0f, top = horizonY, right = size.width, bottom = size.height) {
            drawPath(
                path = curve,
                color = Color.White.copy(alpha = SUN_UNLIT_ALPHA),
                style = Stroke(width = lineWidthPx)
            )
        }

        drawLine(
            color = Color.White.copy(alpha = SUN_HORIZON_ALPHA),
            start = Offset(0f, horizonY),
            end = Offset(size.width, horizonY),
            strokeWidth = 1.dp.toPx()
        )

        val phase = path.phase(nowEpochMillis)
        val sunCenter = Offset(
            x = ((phase + PI) / (2.0 * PI)).toFloat() * size.width,
            y = middle - cos(phase).toFloat() * amplitude
        )
        if (path.isUp(nowEpochMillis)) {
            drawCircle(color = Color.White.copy(alpha = SUN_GLOW_ALPHA), radius = glowRadiusPx, center = sunCenter)
            drawCircle(color = Color.White, radius = sunRadiusPx, center = sunCenter)
        } else {
            drawCircle(color = Color.White.copy(alpha = SUN_HORIZON_ALPHA), radius = sunRadiusPx, center = sunCenter)
        }
    }
}

private fun buildSunCurve(width: Float, middle: Float, amplitude: Float): Path = Path().apply {
    var x = 0f
    while (x <= width) {
        val phase = (x / width) * FULL_TURN_RAD - PI.toFloat()
        val y = middle - cos(phase) * amplitude
        if (x == 0f) moveTo(x, y) else lineTo(x, y)
        x += SUN_STEP_PX
    }
    val endY = middle - cos(PI.toFloat()) * amplitude
    lineTo(width, endY)
}
