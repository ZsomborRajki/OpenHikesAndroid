package app.openhikes.feature.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.ui.components.SheetHeader
import app.openhikes.core.ui.components.SheetHeaderNavigation
import app.openhikes.core.ui.format.WeatherForecastClock
import app.openhikes.core.ui.format.rememberIs24HourClock
import app.openhikes.core.ui.link.rememberLinkOpener
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.delay

private val HeaderGap = 8.dp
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
    val openLink = rememberLinkOpener()

    WeatherDetailScreen(
        uiState = uiState,
        onClose = onClose,
        onRetry = viewModel::onRetry,
        onOpenUrl = openLink,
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
    val openLink = rememberLinkOpener()

    WeatherDetailScreen(
        uiState = uiState,
        onClose = onClose,
        onRetry = viewModel::onRetry,
        onOpenUrl = openLink,
        modifier = modifier
    )
}

/**
 * Stateless forecast sheet used in runtime, previews, UI tests, and screenshot tests: the place and
 * a Close button, the weather there now, the coming hours and days, and what else a hiker plans by.
 * It stands on the sheet's own surface, like every other sheet screen.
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
    val forecastZone = remember(uiState.forecastTimeZoneId, uiState.snapshot?.forecastTimeZoneId, readerZoneId) {
        resolveForecastZone(uiState.forecastTimeZoneId, uiState.snapshot?.forecastTimeZoneId, readerZoneId)
    }
    val clock = remember(forecastZone, locale, readerZoneId, is24Hour) {
        WeatherForecastClock(forecastZone, locale, readerZoneId, is24Hour)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)
    ) {
        WeatherDetailHeader(placeName = uiState.displayPlaceName, askedName = uiState.eyebrow, onClose = onClose)
        WeatherTownChangeAnnouncement(
            town = uiState.resolvedCityName,
            modifier = Modifier
                .fillMaxWidth()
                .height(HeaderGap)
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(WeatherCardSpacing),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = WeatherContentPadding)
                .padding(bottom = WeatherContentPadding)
        ) {
            WeatherDetailBody(uiState = uiState, clock = clock, onRetry = onRetry, onOpenUrl = onOpenUrl)
            WeatherDataLinks(onOpenUrl = onOpenUrl)
        }
    }
}

/** The town the forecast is for, over the trail or place asked about where it goes by another name. */
@Composable
private fun WeatherDetailHeader(placeName: String?, askedName: String?, onClose: () -> Unit) {
    SheetHeader(
        title = placeName ?: stringResource(R.string.weather_my_location),
        navigation = SheetHeaderNavigation.CLOSE,
        onNavigate = onClose,
        navigationTestTag = OpenHikesTestTags.WEATHER_DETAIL_DONE,
        navigationDescription = stringResource(R.string.weather_done_description),
        subtitle = askedName?.let { name ->
            {
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    )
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
 * sit silent, or repeat the header, after the Close button. It takes the gap under the header, for
 * a region of no size is left out of what TalkBack is told of.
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
private fun WeatherDetailBody(
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock,
    onRetry: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val snapshot = uiState.snapshot
    // Always first, so a warning stays where it is as the forecast arrives, and in sight at any text size.
    val warnings = (snapshot?.standingAlertsAt(uiState.nowEpochMillis) as? WeatherAlerts.Active)?.alerts
        ?: listOfNotNull(uiState.warningWithoutForecast?.alert)
    if (warnings.isNotEmpty()) {
        WeatherAlertsCard(
            alerts = WeatherAlertSummary.worstFirst(warnings),
            staleCheckAgeSeconds = uiState.staleWarningCheckAgeSeconds,
            onOpenUrl = onOpenUrl
        )
    }
    when {
        snapshot != null -> WeatherReading(
            snapshot = snapshot,
            uiState = uiState,
            clock = clock,
            onRetry = onRetry
        )
        uiState.badgeState is WeatherBadgeState.Loading -> {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = LoadingVerticalPadding)
            ) {
                CircularProgressIndicator()
            }
        }
        else -> WeatherUnavailableNotice(
            placeName = uiState.displayPlaceName,
            retriesAutomatically = uiState.retriesAutomatically,
            onRetry = onRetry
        )
    }
}

@Composable
private fun WeatherReading(
    snapshot: WeatherSnapshot,
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock,
    onRetry: () -> Unit
) {
    val nowEpochMillis = uiState.nowEpochMillis
    val upcomingDays = remember(snapshot.days, nowEpochMillis, clock.zoneId) {
        WeatherDaySummary.upcoming(
            snapshot.days.filter { it.highTemperatureCelsius.isFinite() && it.lowTemperatureCelsius.isFinite() },
            nowEpochMillis,
            clock.zoneId
        )
    }
    val today = remember(upcomingDays, nowEpochMillis, clock.zoneId) {
        WeatherDaySummary.today(upcomingDays, nowEpochMillis, clock.zoneId)
    }

    WeatherCurrentConditions(
        snapshot = snapshot,
        placeName = uiState.displayPlaceName,
        today = today,
        temperatureUnit = uiState.units.temperature
    )
    if (uiState.showRefreshNotice) {
        WeatherRefreshNoticeCard(
            snapshot = snapshot,
            nowEpochMillis = nowEpochMillis,
            refreshStatus = uiState.refreshStatus,
            onRetry = onRetry
        )
    }
    WeatherForecast(
        snapshot = snapshot,
        upcomingDays = upcomingDays,
        today = today,
        uiState = uiState,
        clock = clock
    )
    WeatherFacts(snapshot = snapshot, today = today, uiState = uiState, clock = clock)
}

/** The coming hours and days. */
@Composable
private fun WeatherForecast(
    snapshot: WeatherSnapshot,
    upcomingDays: List<WeatherDaySummary>,
    today: WeatherDaySummary?,
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock
) {
    val nowEpochMillis = uiState.nowEpochMillis
    val temperatureUnit = uiState.units.temperature
    val upcomingHours = remember(snapshot.hourly, nowEpochMillis) {
        WeatherHourSummary.upcoming(
            snapshot.hourly.filter { it.temperatureCelsius.isFinite() },
            nowEpochMillis
        )
    }
    if (upcomingHours.isNotEmpty()) {
        WeatherHourlyCard(
            hours = upcomingHours,
            nowEpochMillis = nowEpochMillis,
            clock = clock,
            temperatureUnit = temperatureUnit
        )
    }
    if (upcomingDays.isNotEmpty()) {
        WeatherDailyCard(days = upcomingDays, today = today, clock = clock, temperatureUnit = temperatureUnit)
    }
}

/** Wind, sun, visibility, daylight, whether a warning stands, and when the reading was taken. */
@Composable
private fun WeatherFacts(
    snapshot: WeatherSnapshot,
    today: WeatherDaySummary?,
    uiState: WeatherDetailUiState,
    clock: WeatherForecastClock
) {
    val nowEpochMillis = uiState.nowEpochMillis
    snapshot.conditions.wind?.let { wind ->
        WeatherWindCard(wind = wind, distanceUnit = uiState.units.distance)
    }
    snapshot.conditions.uvIndex?.let { WeatherUvCard(uvIndex = it) }
    snapshot.conditions.visibilityMeters?.takeIf { it.isFinite() }?.let { meters ->
        WeatherVisibilityCard(meters = meters, distanceUnit = uiState.units.distance)
    }
    val daylight = if (snapshot.days.isNotEmpty()) today?.daylight else snapshot.daylight
    if (daylight != null && daylight.hasDaylightTimes) {
        WeatherDaylightCard(daylight = daylight, nowEpochMillis = nowEpochMillis, clock = clock)
    }
    WeatherWarningsStatusCard(alerts = snapshot.standingAlertsAt(nowEpochMillis))
    Text(
        text = stringResource(
            R.string.weather_label_value,
            stringResource(R.string.weather_updated_label),
            clock.formatTime(snapshot.capturedAtEpochMillis)
        ),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(OpenHikesTestTags.WEATHER_DETAIL_UPDATED)
    )
}

private fun resolveForecastZone(
    preferredTimeZoneId: String?,
    snapshotTimeZoneId: String?,
    readerZoneId: ZoneId
): ZoneId {
    val snapshotZone = WeatherForecastClock.resolveZoneId(snapshotTimeZoneId, fallback = readerZoneId)
    return WeatherForecastClock.resolveZoneId(preferredTimeZoneId, fallback = snapshotZone)
}
