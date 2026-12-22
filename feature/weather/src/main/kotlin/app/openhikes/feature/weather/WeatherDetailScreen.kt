package app.openhikes.feature.weather

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherSky
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherToday
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.delay

private val SheetBottomPadding = 28.dp
private val TopBarHorizontalPadding = 12.dp
private val TopBarVerticalPadding = 4.dp
private val TitleFoldDp = 112.dp
private val LoadingVerticalPadding = 48.dp

// Long enough for TalkBack to pick a changed town up, even behind speech already under way.
internal const val TOWN_ANNOUNCEMENT_HOLD_MILLIS = 5_000L

/**
 * Stateful Weather Detail destination collecting [WeatherDetailViewModel] state.
 */
@Composable
fun WeatherDetailRoute(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WeatherDetailViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    WeatherDetailScreen(
        uiState = uiState,
        onClose = onClose,
        onRetry = viewModel::onRetry,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier
    )
}

/**
 * Weather Detail destination for one given place, collecting [PlaceWeatherDetailViewModel] state;
 * for a tapped severe-weather notification, the place its [warning] was checked at.
 */
@Composable
fun PlaceWeatherDetailRoute(
    place: WeatherSubject.Place,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    warning: OpenedWeatherWarning? = null,
    viewModel: PlaceWeatherDetailViewModel =
        hiltViewModel<PlaceWeatherDetailViewModel, PlaceWeatherDetailViewModel.Factory>(
            key = place.key + warning?.id.orEmpty()
        ) { factory ->
            factory.create(place, warning)
        }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = LocalUriHandler.current

    WeatherDetailScreen(
        uiState = uiState,
        onClose = onClose,
        onRetry = viewModel::onRetry,
        onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
        modifier = modifier
    )
}

/**
 * Stateless full-detail weather forecast sheet used in runtime, previews, UI tests, and
 * screenshot tests.
 */
@Composable
fun WeatherDetailScreen(
    uiState: WeatherDetailUiState,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    locale: Locale = LocalLocale.current.platformLocale,
    readerZoneId: ZoneId = ZoneId.systemDefault(),
    is24Hour: Boolean = rememberIs24HourClock()
) {
    val palette = remember(uiState.snapshot, uiState.nowEpochMillis) {
        (uiState.snapshot?.let { WeatherSky.fromSnapshot(it, uiState.nowEpochMillis) } ?: WeatherSky.Unknown)
            .toPalette()
    }
    val scrollState = rememberScrollState()
    val foldPx = with(LocalDensity.current) { TitleFoldDp.toPx() }
    val showBarTitle by remember(scrollState, foldPx) {
        derivedStateOf { scrollState.value > foldPx }
    }
    val forecastZone = remember(uiState.forecastTimeZoneId, uiState.snapshot?.forecastTimeZoneId, readerZoneId) {
        resolveForecastZone(uiState.forecastTimeZoneId, uiState.snapshot?.forecastTimeZoneId, readerZoneId)
    }
    val clock = remember(forecastZone, locale, readerZoneId, is24Hour) {
        WeatherForecastClock(forecastZone, locale, readerZoneId, is24Hour)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.zenith, palette.horizon)))
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)
    ) {
        WeatherDetailTopBar(
            uiState = uiState,
            showTitle = showBarTitle,
            palette = palette,
            onClose = onClose
        )
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
                modifier = Modifier
                    .widthIn(max = WeatherReadableMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = WeatherCardPadding)
                    .padding(bottom = SheetBottomPadding)
            ) {
                WeatherAttributionBanner(palette = palette, onOpenUrl = onOpenUrl)
                WeatherDetailBody(
                    uiState = uiState,
                    clock = clock,
                    palette = palette,
                    onRetry = onRetry,
                    onOpenUrl = onOpenUrl
                )
                WeatherDataSource(palette = palette, onOpenUrl = onOpenUrl)
            }
        }
    }
}

/**
 * Tells TalkBack once when the town on an open sheet becomes another town, as the forecast moves
 * with the hiker: a polite live region that speaks only on that change. Not the first town found as
 * the sheet opens, not the subject's own title standing in while the next town is looked up, not
 * the same town found again, and not again after rotation (the last town survives it; the
 * announcement does not). Every other update of the sheet (each reading, each clock tick) leaves it
 * unchanged, so it is never spoken for them.
 *
 * The region carries no words except for the few seconds an announcement is held: a leaf with a
 * content description, even an empty one, is a stop of its own for TalkBack, and this one would
 * sit silent, or repeat the header, before the Close button.
 */
@Composable
private fun WeatherTownChangeAnnouncement(town: String?, modifier: Modifier = Modifier) {
    var lastTown by rememberSaveable { mutableStateOf(town) }
    var announcedTown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(town) {
        if (town != null && town != lastTown) {
            if (lastTown != null) announcedTown = town
            lastTown = town
        }
    }
    LaunchedEffect(announcedTown) {
        if (announcedTown != null) {
            delay(TOWN_ANNOUNCEMENT_HOLD_MILLIS)
            announcedTown = null
        }
    }
    val announcement = announcedTown?.let { stringResource(R.string.weather_conditions_place_label, it) }
    Box(
        modifier = modifier
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (announcement != null) contentDescription = announcement
            }
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_TOWN_ANNOUNCEMENT)
    )
}

@Composable
private fun WeatherDetailTopBar(
    uiState: WeatherDetailUiState,
    showTitle: Boolean,
    palette: WeatherSkyPalette,
    onClose: () -> Unit
) {
    val title = uiState.displayPlaceName ?: stringResource(R.string.weather_my_location)
    val titleAlpha by animateFloatAsState(
        targetValue = if (showTitle) 1f else 0f,
        label = "weatherBarTitleAlpha"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TopBarHorizontalPadding, vertical = TopBarVerticalPadding)
    ) {
        // Balances the Close button, and holds the sheet's announcement of a changed town.
        WeatherTownChangeAnnouncement(
            town = uiState.resolvedCityName,
            modifier = Modifier.defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    // Read while drawing, so the fade never composes the bar again.
                    .graphicsLayer { alpha = titleAlpha }
                    .then(
                        if (showTitle) {
                            Modifier.semantics { heading() }
                        } else {
                            Modifier.clearAndSetSemantics {}
                        }
                    )
            )
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .defaultMinSize(minWidth = WeatherTouchTarget, minHeight = WeatherTouchTarget)
                .testTag(OpenHikesTestTags.WEATHER_DETAIL_DONE)
        ) {
            Icon(
                painter = painterResource(OpenHikesIcons.Close),
                contentDescription = stringResource(R.string.weather_done_description),
                tint = palette.primaryText
            )
        }
    }
}

@Composable
private fun WeatherDetailBody(
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock,
    palette: WeatherSkyPalette,
    onRetry: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val snapshot = uiState.snapshot
    uiState.warningWithoutForecast?.let { warning ->
        WeatherAlertsCard(alerts = listOf(warning), palette = palette, onOpenUrl = onOpenUrl)
    }
    when {
        snapshot != null -> WeatherReadingPanels(
            snapshot = snapshot,
            uiState = uiState,
            clock = clock,
            palette = palette,
            onRetry = onRetry,
            onOpenUrl = onOpenUrl
        )
        uiState.badgeState is WeatherBadgeState.Loading -> {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LoadingVerticalPadding)
            ) {
                CircularProgressIndicator(color = palette.primaryText)
            }
        }
        else -> WeatherUnavailableNotice(
            placeName = uiState.displayPlaceName,
            palette = palette,
            onRetry = onRetry
        )
    }
}

@Composable
private fun WeatherReadingPanels(
    snapshot: WeatherSnapshot,
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock,
    palette: WeatherSkyPalette,
    onRetry: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val nowEpochMillis = uiState.nowEpochMillis
    val units = uiState.units
    val upcomingDays = remember(snapshot.days, nowEpochMillis, clock.zoneId) {
        WeatherDaySummary.upcoming(
            snapshot.days.filter { it.highTemperatureCelsius.isFinite() && it.lowTemperatureCelsius.isFinite() },
            nowEpochMillis,
            clock.zoneId
        )
    }
    val today = remember(upcomingDays, nowEpochMillis, snapshot.capturedAtEpochMillis, clock.zoneId) {
        WeatherToday.resolve(upcomingDays, nowEpochMillis, snapshot.capturedAtEpochMillis, clock.zoneId)
    }
    val upcomingHours = remember(snapshot.hourly, nowEpochMillis) {
        WeatherHourSummary.upcoming(
            snapshot.hourly.filter { it.temperatureCelsius.isFinite() },
            nowEpochMillis
        )
    }

    WeatherHero(
        snapshot = snapshot,
        placeName = uiState.displayPlaceName,
        eyebrow = uiState.eyebrow,
        today = today?.day,
        temperatureUnit = units.temperature,
        palette = palette
    )
    if (uiState.showRefreshNotice) {
        WeatherRefreshNoticeCard(
            snapshot = snapshot,
            nowEpochMillis = nowEpochMillis,
            refreshStatus = uiState.refreshStatus,
            palette = palette,
            onRetry = onRetry
        )
    }
    WeatherForecastPanels(
        snapshot = snapshot,
        upcomingHours = upcomingHours,
        upcomingDays = upcomingDays,
        today = today,
        nowEpochMillis = nowEpochMillis,
        clock = clock,
        temperatureUnit = units.temperature,
        palette = palette,
        onOpenUrl = onOpenUrl
    )
    WeatherConditionsPanels(
        snapshot = snapshot,
        today = today,
        nowEpochMillis = nowEpochMillis,
        clock = clock,
        units = units,
        palette = palette
    )
}

@Suppress("LongParameterList")
@Composable
private fun WeatherForecastPanels(
    snapshot: WeatherSnapshot,
    upcomingHours: List<WeatherHourSummary>,
    upcomingDays: List<WeatherDaySummary>,
    today: WeatherToday?,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    temperatureUnit: TemperatureUnit,
    palette: WeatherSkyPalette,
    onOpenUrl: (String) -> Unit
) {
    val activeAlerts = (snapshot.standingAlertsAt(nowEpochMillis) as? WeatherAlerts.Active)?.alerts
    if (!activeAlerts.isNullOrEmpty()) {
        WeatherAlertsCard(
            alerts = WeatherAlertSummary.worstFirst(activeAlerts),
            palette = palette,
            onOpenUrl = onOpenUrl
        )
    }
    if (upcomingHours.isNotEmpty()) {
        WeatherHourlyCard(
            hours = upcomingHours,
            nowEpochMillis = nowEpochMillis,
            clock = clock,
            temperatureUnit = temperatureUnit,
            palette = palette
        )
    }
    if (upcomingDays.isNotEmpty()) {
        WeatherDailyCard(
            days = upcomingDays,
            today = today?.day,
            currentTemperatureCelsius = if (today?.holdsReading == true) snapshot.temperatureCelsius else null,
            clock = clock,
            temperatureUnit = temperatureUnit,
            palette = palette
        )
    }
}

@Composable
private fun WeatherConditionsPanels(
    snapshot: WeatherSnapshot,
    today: WeatherToday?,
    nowEpochMillis: Long,
    clock: WeatherForecastClock,
    units: RegionalUnits,
    palette: WeatherSkyPalette
) {
    WeatherExposureTiles(
        temperatureCelsius = snapshot.temperatureCelsius,
        conditions = snapshot.conditions,
        temperatureUnit = units.temperature,
        palette = palette
    )
    snapshot.conditions.wind?.takeIf { it.hasAnyMeasurement }?.let { wind ->
        WeatherWindCard(wind = wind, distanceUnit = units.distance, palette = palette)
    }
    val activeDaylight = if (snapshot.days.isNotEmpty()) today?.daylight else snapshot.daylight
    if (activeDaylight != null && activeDaylight.hasDaylightTimes) {
        WeatherDaylightCard(
            daylight = activeDaylight,
            nowEpochMillis = nowEpochMillis,
            clock = clock,
            palette = palette
        )
    }
    WeatherContextTiles(conditions = snapshot.conditions, units = units, palette = palette)
    WeatherStandingCard(snapshot = snapshot, nowEpochMillis = nowEpochMillis, clock = clock, palette = palette)
}

private fun resolveForecastZone(
    preferredTimeZoneId: String?,
    snapshotTimeZoneId: String?,
    readerZoneId: ZoneId
): ZoneId {
    val snapshotZone = WeatherForecastClock.resolveZoneId(snapshotTimeZoneId, fallback = readerZoneId)
    return WeatherForecastClock.resolveZoneId(preferredTimeZoneId, fallback = snapshotZone)
}
