package app.openhikes.feature.weather

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherCredit
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherFeel
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.WeatherReadingFormatter
import app.openhikes.core.ui.format.rememberFormatterWords
import app.openhikes.core.ui.format.uppercaseForLabel
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.text.NumberFormat

private val AttributionGap = 14.dp
private val HeroSpacing = 2.dp
private val HeroTemperatureSize = 84.sp
private val UnavailableGlyphSize = 52.dp
private val UnavailableVerticalPadding = 28.dp
private val AlertIconSize = 22.dp
private val AlertChevronSize = 18.dp
private val TileMinHeight = 96.dp
private val TileSpacing = 6.dp
private val UvScaleThickness = 5.dp
private val UvMarkerRing = 2.dp
private val StandingNoteSpacing = 8.dp
private const val UV_RING_ALPHA = 0.45f
private const val ALERT_WARNING_COLOR = 0xFFFFD54F
private val UvScaleColors = listOf(
    Color(0xFF4CAF50),
    Color(0xFFFFEB3B),
    Color(0xFFFF9800),
    Color(0xFFF44336),
    Color(0xFF9C27B0)
)

private data class WeatherHeroCopy(
    val titleText: String,
    val conditionText: String,
    val tempNarrow: String,
    val rangeShort: String?,
    val spokenLabel: String,
    val spokenValue: String
)

private data class SimpleTileSpec(
    val title: String,
    @param:DrawableRes val iconRes: Int,
    val value: String,
    val spokenValue: String = value
)

/**
 * Provider credit and license link placed at the top of the sheet so attribution is visible
 * without scrolling at any sheet height or accessibility font scale.
 */
@Composable
internal fun WeatherAttributionBanner(
    palette: WeatherSkyPalette,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val providerMark = stringResource(R.string.weather_provider_mark)
    val openExternal = stringResource(R.string.weather_open_external_link)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AttributionGap, Alignment.CenterHorizontally),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minHeight = WeatherTouchTarget)
                .semantics(mergeDescendants = true) { contentDescription = providerMark }
                .testTag(OpenHikesTestTags.WEATHER_MARK)
        ) {
            Text(
                text = providerMark,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryText,
                maxLines = 1
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
                .clickable(role = Role.Button, onClickLabel = openExternal) {
                    onOpenUrl(WeatherCredit.LICENSE_URL)
                }
                .testTag(OpenHikesTestTags.WEATHER_LEGAL_LINK_TOP)
        ) {
            Text(
                text = stringResource(R.string.weather_legal_link_short),
                style = MaterialTheme.typography.labelLarge,
                textDecoration = TextDecoration.Underline,
                color = palette.primaryText,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun WeatherHero(
    snapshot: WeatherSnapshot,
    placeName: String?,
    eyebrow: String?,
    today: WeatherDaySummary?,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    val copy = buildWeatherHeroCopy(snapshot, placeName, today, temperatureUnit)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(HeroSpacing),
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = copy.spokenLabel
                stateDescription = copy.spokenValue
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
    ) {
        if (eyebrow != null) {
            Text(
                text = eyebrow.uppercaseForLabel(locale),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = copy.titleText,
            style = MaterialTheme.typography.headlineMedium,
            color = palette.primaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        Text(
            text = copy.tempNarrow,
            fontSize = HeroTemperatureSize,
            fontWeight = FontWeight.Thin,
            color = palette.primaryText,
            maxLines = 1
        )
        Text(
            text = copy.conditionText,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            color = palette.primaryText,
            textAlign = TextAlign.Center
        )
        if (copy.rangeShort != null) {
            Text(
                text = copy.rangeShort,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = palette.primaryText
            )
        }
    }
}

@Composable
private fun buildWeatherHeroCopy(
    snapshot: WeatherSnapshot,
    placeName: String?,
    today: WeatherDaySummary?,
    temperatureUnit: TemperatureUnit
): WeatherHeroCopy {
    val conditionText = stringResource(WeatherPresentationMapper.conditionStringRes(snapshot.conditionCode))
    val tempSpoken = WeatherReadingFormatter.formatTemperatureSpoken(snapshot.temperatureCelsius, temperatureUnit)
    val validToday = today?.takeIf {
        it.highTemperatureCelsius.isFinite() && it.lowTemperatureCelsius.isFinite()
    }
    val rangeShort = validToday?.let {
        stringResource(
            R.string.weather_high_low_short,
            WeatherReadingFormatter.formatTemperatureNarrow(it.highTemperatureCelsius, temperatureUnit),
            WeatherReadingFormatter.formatTemperatureNarrow(it.lowTemperatureCelsius, temperatureUnit)
        )
    }
    val rangeSpoken = validToday?.let {
        stringResource(
            R.string.weather_high_low_spoken,
            WeatherReadingFormatter.formatTemperatureSpoken(it.highTemperatureCelsius, temperatureUnit),
            WeatherReadingFormatter.formatTemperatureSpoken(it.lowTemperatureCelsius, temperatureUnit)
        )
    }
    val spokenLabel = if (placeName != null) {
        stringResource(R.string.weather_conditions_place_label, placeName)
    } else {
        stringResource(R.string.weather_conditions_here_label)
    }
    val spokenValue = if (rangeSpoken !=
        null
    ) {
        "$tempSpoken, $conditionText, $rangeSpoken"
    } else {
        "$tempSpoken, $conditionText"
    }
    return WeatherHeroCopy(
        titleText = placeName ?: stringResource(R.string.weather_my_location),
        conditionText = conditionText,
        tempNarrow = WeatherReadingFormatter.formatTemperatureNarrow(snapshot.temperatureCelsius, temperatureUnit),
        rangeShort = rangeShort,
        spokenLabel = spokenLabel,
        spokenValue = spokenValue
    )
}

@Composable
internal fun WeatherUnavailableNotice(
    placeName: String?,
    palette: WeatherSkyPalette,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val heading = if (placeName != null) {
        stringResource(R.string.weather_unavailable_title_place, placeName)
    } else {
        stringResource(R.string.weather_unavailable_title_here)
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(StandingNoteSpacing),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = UnavailableVerticalPadding)
    ) {
        Icon(
            painter = painterResource(OpenHikesIcons.CloudOff),
            contentDescription = null,
            tint = palette.primaryText,
            modifier = Modifier.size(UnavailableGlyphSize)
        )
        Text(
            text = heading,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE)
        )
        Text(
            text = stringResource(R.string.weather_unavailable_body),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.primaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(StandingNoteSpacing))
        FilledTonalButton(
            onClick = onRetry,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = palette.panelSurface,
                contentColor = palette.primaryText
            ),
            modifier = Modifier
                .defaultMinSize(minHeight = WeatherTouchTarget)
                .testTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
        ) {
            Text(text = stringResource(R.string.weather_retry_button))
        }
    }
}

@Composable
internal fun WeatherAlertsCard(
    alerts: List<WeatherAlertSummary>,
    palette: WeatherSkyPalette,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    WeatherCard(
        title = stringResource(R.string.weather_section_warnings),
        iconRes = OpenHikesIcons.Warning,
        palette = palette,
        modifier = modifier
    ) {
        alerts.forEachIndexed { index, alert ->
            if (index > 0) WeatherRule(palette = palette)
            val openHint = stringResource(R.string.weather_warning_open_hint, alert.source)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = WeatherTouchTarget)
                    .clickable(role = Role.Button, onClickLabel = openHint) {
                        onOpenUrl(alert.detailsUrl)
                    }
                    .semantics(mergeDescendants = true) {
                        onClick(label = openHint, action = null)
                    }
                    .padding(vertical = WeatherRowVerticalPadding)
                    .testTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
            ) {
                Icon(
                    painter = painterResource(
                        if (alert.severity.rank >= WeatherAlertSeverity.SEVERE.rank) {
                            OpenHikesIcons.Warning
                        } else {
                            OpenHikesIcons.Info
                        }
                    ),
                    contentDescription = null,
                    tint = Color(ALERT_WARNING_COLOR),
                    modifier = Modifier.size(AlertIconSize)
                )
                WeatherAlertText(alert = alert, palette = palette, modifier = Modifier.weight(1f))
                Icon(
                    painter = painterResource(OpenHikesIcons.OpenInNew),
                    contentDescription = null,
                    tint = palette.quietText,
                    modifier = Modifier.size(AlertChevronSize)
                )
            }
        }
    }
}

@Composable
private fun WeatherAlertText(alert: WeatherAlertSummary, palette: WeatherSkyPalette, modifier: Modifier = Modifier) {
    Column(verticalArrangement = Arrangement.spacedBy(HeroSpacing), modifier = modifier) {
        // Authorities word their warnings in their own language (NWS: English) whatever the app's
        // language, so TalkBack is told to read the title with that language's voice.
        val title = remember(alert.summary, alert.languageTag) {
            val language = alert.languageTag
            if (language == null) {
                AnnotatedString(alert.summary)
            } else {
                AnnotatedString(alert.summary, SpanStyle(localeList = LocaleList(language)))
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.primaryText
        )
        // The authority's grade in words, so it is read out and not carried by the icon alone.
        AlertSeverityLabels[alert.severity]?.let { labelRes ->
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = palette.primaryText
            )
        }
        Text(
            text = stringResource(R.string.weather_warning_issued_by, alert.source),
            style = MaterialTheme.typography.bodySmall,
            color = palette.quietText
        )
    }
}

private val AlertSeverityLabels: Map<WeatherAlertSeverity, Int> = mapOf(
    WeatherAlertSeverity.EXTREME to R.string.weather_warning_severity_extreme,
    WeatherAlertSeverity.SEVERE to R.string.weather_warning_severity_severe,
    WeatherAlertSeverity.MODERATE to R.string.weather_warning_severity_moderate,
    WeatherAlertSeverity.MINOR to R.string.weather_warning_severity_minor
)

@Composable
internal fun WeatherExposureTiles(
    temperatureCelsius: Double,
    conditions: WeatherConditions,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val locale = LocalLocale.current.platformLocale
    val words = rememberFormatterWords()
    val apparentCelsius = conditions.apparentTemperatureCelsius?.takeIf { it.isFinite() }
    val feelCaption = apparentCelsius?.let {
        when (WeatherFeel.from(it, temperatureCelsius)) {
            WeatherFeel.COLDER -> stringResource(R.string.weather_feel_colder)
            WeatherFeel.SIMILAR -> stringResource(R.string.weather_feel_similar)
            WeatherFeel.WARMER -> stringResource(R.string.weather_feel_warmer)
        }
    }
    val tiles = listOfNotNull<@Composable (Modifier) -> Unit>(
        apparentCelsius?.let { apparent ->
            { tileModifier ->
                val caption = feelCaption.orEmpty()
                val spokenTemp = WeatherReadingFormatter.formatTemperatureSpoken(apparent, temperatureUnit)
                WeatherTile(
                    title = stringResource(R.string.weather_tile_feels_like),
                    iconRes = OpenHikesIcons.Thermostat,
                    value = WeatherReadingFormatter.formatTemperatureNarrow(apparent, temperatureUnit),
                    palette = palette,
                    spokenValue = "$spokenTemp, $caption",
                    modifier = tileModifier
                ) {
                    Text(caption, style = MaterialTheme.typography.bodySmall, color = palette.quietText)
                }
            }
        },
        conditions.uvIndex?.let { uv ->
            { tileModifier ->
                WeatherTile(
                    title = stringResource(R.string.weather_tile_uv),
                    iconRes = OpenHikesIcons.WbSunny,
                    value = NumberFormat.getIntegerInstance(locale).format(uv.value),
                    palette = palette,
                    spokenValue = WeatherReadingFormatter.formatUvIndex(uv, words),
                    modifier = tileModifier
                ) {
                    Text(
                        text = WeatherReadingFormatter.uvCategoryLabel(uv.category, words),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.primaryText
                    )
                    WeatherUvScale(uv.scaleFraction, Modifier.padding(top = UvScaleThickness))
                }
            }
        }
    )
    when (tiles.size) {
        0 -> Unit
        1 -> tiles[0](modifier.fillMaxWidth())
        else -> WeatherTilePair(modifier = modifier, leading = tiles[0], trailing = tiles[1])
    }
}

@Composable
internal fun WeatherContextTiles(
    conditions: WeatherConditions,
    units: RegionalUnits,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val tiles = buildContextTiles(conditions, units)
    if (tiles.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
        modifier = modifier.fillMaxWidth()
    ) {
        tiles.chunked(2).forEach { chunk ->
            if (chunk.size == 2) {
                val (first, second) = chunk[0] to chunk[1]
                WeatherTilePair(
                    leading = { pairModifier ->
                        WeatherTile(
                            title = first.title,
                            iconRes = first.iconRes,
                            value = first.value,
                            palette = palette,
                            spokenValue = first.spokenValue,
                            modifier = pairModifier
                        )
                    },
                    trailing = { pairModifier ->
                        WeatherTile(
                            title = second.title,
                            iconRes = second.iconRes,
                            value = second.value,
                            palette = palette,
                            spokenValue = second.spokenValue,
                            modifier = pairModifier
                        )
                    }
                )
            } else {
                val only = chunk[0]
                WeatherTile(
                    title = only.title,
                    iconRes = only.iconRes,
                    value = only.value,
                    palette = palette,
                    spokenValue = only.spokenValue,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun buildContextTiles(conditions: WeatherConditions, units: RegionalUnits): List<SimpleTileSpec> {
    fun spec(
        value: Double?,
        title: String,
        iconRes: Int,
        spoken: ((Double) -> String)? = null,
        format: (Double) -> String
    ) = value?.takeIf { it.isFinite() }?.let {
        val formatted = format(it)
        SimpleTileSpec(
            title = title,
            iconRes = iconRes,
            value = formatted,
            spokenValue = spoken?.invoke(it) ?: formatted
        )
    }

    return listOfNotNull(
        spec(
            conditions.humidityFraction,
            stringResource(R.string.weather_tile_humidity),
            OpenHikesIcons.WaterDrop
        ) { WeatherReadingFormatter.formatPercentage(it) },
        spec(
            conditions.dewPointCelsius,
            stringResource(R.string.weather_tile_dew_point),
            OpenHikesIcons.WaterDrop,
            spoken = { WeatherReadingFormatter.formatTemperatureSpoken(it, units.temperature) }
        ) { WeatherReadingFormatter.formatTemperatureNarrow(it, units.temperature) },
        spec(
            conditions.visibilityMeters,
            stringResource(R.string.weather_tile_visibility),
            OpenHikesIcons.Visibility
        ) { WeatherReadingFormatter.formatVisibility(it, units.distance) },
        spec(
            conditions.cloudCoverFraction,
            stringResource(R.string.weather_tile_cloud_cover),
            OpenHikesIcons.Cloud
        ) { WeatherReadingFormatter.formatPercentage(it) },
        spec(
            conditions.pressureHpa,
            stringResource(R.string.weather_tile_pressure),
            OpenHikesIcons.Speed
        ) { WeatherReadingFormatter.formatPressure(it, units.pressure) },
        spec(
            conditions.precipitationMmPerHour,
            stringResource(R.string.weather_tile_precipitation),
            OpenHikesIcons.Rainy
        ) { WeatherReadingFormatter.formatPrecipitation(it, units.precipitation) }
    )
}

@Composable
private fun WeatherTilePair(
    leading: @Composable (Modifier) -> Unit,
    trailing: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier
) {
    if (isLargeWeatherFontScale()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
            modifier = modifier.fillMaxWidth()
        ) {
            leading(Modifier.fillMaxWidth())
            trailing(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
            modifier = modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max)
        ) {
            leading(Modifier.weight(1f).fillMaxHeight())
            trailing(Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun WeatherTile(
    title: String,
    @DrawableRes iconRes: Int,
    value: String,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier,
    spokenValue: String = value,
    detail: @Composable ColumnScope.() -> Unit = {}
) {
    val shape = RoundedCornerShape(WeatherCardCornerRadius)
    Column(
        verticalArrangement = Arrangement.spacedBy(TileSpacing),
        modifier = modifier
            .defaultMinSize(minHeight = TileMinHeight)
            .clip(shape)
            .background(palette.panelSurface, shape)
            .padding(WeatherCardPadding)
            .semantics(mergeDescendants = true) {
                contentDescription = title
                stateDescription = spokenValue
            }
    ) {
        WeatherCardHeading(title = title, iconRes = iconRes, palette = palette)
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            color = palette.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        detail()
    }
}

@Composable
private fun WeatherUvScale(fraction: Double, modifier: Modifier = Modifier) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(UvScaleThickness + UvMarkerRing * 2)
    ) {
        val barHeight = UvScaleThickness.toPx()
        val barTop = (size.height - barHeight) / 2f
        val corner = CornerRadius(barHeight / 2f, barHeight / 2f)
        drawRoundRect(
            brush = Brush.horizontalGradient(UvScaleColors),
            topLeft = Offset(0f, barTop),
            size = Size(size.width, barHeight),
            cornerRadius = corner
        )
        val radius = (barHeight + UvMarkerRing.toPx()) / 2f
        val cx = (fraction.toFloat().coerceIn(0f, 1f) * (size.width - radius * 2f)) + radius
        val center = Offset(cx, size.height / 2f)
        drawCircle(color = Color.White, radius = radius, center = center)
        drawCircle(
            color = Color.Black.copy(alpha = UV_RING_ALPHA),
            radius = radius,
            center = center,
            style = Stroke(width = UvMarkerRing.toPx())
        )
    }
}

@Composable
internal fun WeatherStandingCard(
    snapshot: WeatherSnapshot,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    palette: WeatherSkyPalette,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(WeatherCardCornerRadius)
    val rows = buildStandingRows(snapshot, nowEpochMillis, clock)

    Column(
        verticalArrangement = Arrangement.spacedBy(StandingNoteSpacing),
        modifier = modifier.fillMaxWidth()
    ) {
        WeatherRows(
            rows = rows,
            palette = palette,
            modifier = Modifier
                .clip(shape)
                .background(palette.panelSurface, shape)
                .padding(horizontal = WeatherCardPadding)
        )
        if (snapshot.alerts == WeatherAlerts.Unavailable) {
            Text(
                text = stringResource(R.string.weather_warnings_unavailable_note),
                style = MaterialTheme.typography.bodySmall,
                color = palette.primaryText,
                modifier = Modifier.padding(horizontal = WeatherCardPadding)
            )
        }
        if (snapshot.isStale(nowEpochMillis)) {
            Text(
                text = stringResource(R.string.weather_stale_note),
                style = MaterialTheme.typography.bodySmall,
                color = palette.primaryText,
                modifier = Modifier.padding(horizontal = WeatherCardPadding)
            )
        }
    }
}

@Composable
private fun buildStandingRows(
    snapshot: WeatherSnapshot,
    nowEpochMillis: Long,
    clock: WeatherForecastClock
): List<WeatherRowItem> {
    val warningsLabel = stringResource(R.string.weather_warnings_row_label)
    val warningsNone = stringResource(R.string.weather_warnings_none)
    val warningsNotReported = stringResource(R.string.weather_warnings_not_reported)
    val warningsNotChecked = stringResource(R.string.weather_warnings_not_checked)
    val updatedLabel = stringResource(R.string.weather_updated_label)
    val ageLabel = stringResource(R.string.weather_age_label)

    return buildList {
        when (snapshot.standingAlertsAt(nowEpochMillis)) {
            WeatherAlerts.Clear -> add(
                WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR, warningsLabel, warningsNone)
            )
            WeatherAlerts.Unavailable -> add(
                WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE, warningsLabel, warningsNotReported)
            )
            null -> add(
                WeatherRowItem(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED, warningsLabel, warningsNotChecked)
            )
            is WeatherAlerts.Active -> Unit
        }
        add(
            WeatherRowItem(
                tag = OpenHikesTestTags.WEATHER_DETAIL_UPDATED,
                label = updatedLabel,
                value = clock.formatTime(snapshot.capturedAtEpochMillis)
            )
        )
        add(
            WeatherRowItem(
                tag = OpenHikesTestTags.WEATHER_DETAIL_AGE,
                label = ageLabel,
                value = WeatherReadingFormatter.formatAge(snapshot.ageSeconds(nowEpochMillis))
            )
        )
    }
}

@Composable
internal fun WeatherDataSource(palette: WeatherSkyPalette, onOpenUrl: (String) -> Unit, modifier: Modifier = Modifier) {
    val openExternal = stringResource(R.string.weather_open_external_link)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(TileSpacing),
        modifier = modifier
            .fillMaxWidth()
            .padding(top = WeatherCardSpacing, start = WeatherCardPadding, end = WeatherCardPadding)
    ) {
        Text(
            text = stringResource(R.string.weather_attribution_full),
            style = MaterialTheme.typography.bodySmall,
            color = palette.primaryText,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_ATTRIBUTION)
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
                .clickable(role = Role.Button, onClickLabel = openExternal) {
                    onOpenUrl(WeatherCredit.WEBSITE_URL)
                }
                .testTag(OpenHikesTestTags.WEATHER_LEGAL_LINK)
        ) {
            Text(
                text = stringResource(R.string.weather_legal_link_full),
                style = MaterialTheme.typography.labelLarge,
                textDecoration = TextDecoration.Underline,
                color = palette.primaryText,
                textAlign = TextAlign.Center
            )
        }
    }
}
