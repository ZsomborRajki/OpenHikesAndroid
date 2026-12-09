package app.openhikes.feature.weather

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherPlaceDescription
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.flow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WeatherDetailScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersAllForecastPanelsAttributionAlertsAndSevenDaysInOrder() {
        val openedUrls = mutableListOf<String>()
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = sampleActiveAlerts())
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h1"), "Thumsee Loop")

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot, trail),
                        resolvedCityName = "Bad Reichenhall",
                        forecastTimeZoneId = WeatherTestFixtures.BERLIN_ZONE,
                        distanceUnit = DistanceUnit.METRIC,
                        nowEpochMillis = now
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = { openedUrls.add(it) },
                    locale = Locale.US,
                    readerZoneId = ZoneId.of(WeatherTestFixtures.BERLIN_ZONE)
                )
            }
        }

        // Open-Meteo top attribution is visible immediately without scrolling.
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_MARK).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_LEGAL_LINK_TOP).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS).assertIsDisplayed()
        composeRule.onNodeWithText("Bad Reichenhall").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertDoesNotExist()

        // Warnings rendered worst-first and link opens authority URL.
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertCountEquals(2)
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)[0].performScrollTo().performClick()
        assertThat(openedUrls).containsExactly("https://example.org/storm")

        // Hourly strip, 7 daily rows, Wind, Daylight, Standing, and Footer attribution.
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY).assertCountEquals(7)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(
            OpenHikesTestTags.WEATHER_DETAIL_LIGHT_REMAINING
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNRISE).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNSET).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_LIGHT_UNTIL).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_ATTRIBUTION).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_LEGAL_LINK).performScrollTo().assertIsDisplayed()
    }

    private fun sampleActiveAlerts(): WeatherAlerts.Active = WeatherAlerts.Active(
        listOf(
            WeatherAlertSummary(
                id = "a-mod",
                summary = "Mountain Wind Advisory",
                severity = WeatherAlertSeverity.MODERATE,
                detailsUrl = "https://example.org/wind",
                source = "Alpine Met"
            ),
            WeatherAlertSummary(
                id = "a-ext",
                summary = "Severe Thunderstorm Warning",
                severity = WeatherAlertSeverity.EXTREME,
                detailsUrl = "https://example.org/storm",
                source = "National Met"
            )
        )
    )

    @Test
    fun arcticDayOmitsDaylightCardAndUnavailableShowsRetryNotice() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val arcticSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            includeDaylightTimes = false,
            alerts = WeatherAlerts.Unavailable
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(
                            arcticSnapshot,
                            WeatherSubject.Place(WeatherTestFixtures.THUMSEE_COORDINATE, "Tromsø")
                        ),
                        forecastTimeZoneId = "Europe/Oslo",
                        distanceUnit = DistanceUnit.METRIC,
                        nowEpochMillis = now
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("Europe/Oslo")
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_LIGHT_REMAINING).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNRISE).assertDoesNotExist()
        composeRule.onNodeWithTag(
            OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun unavailableNoticeTriggersRetryAndClose() {
        var retries = 0
        var closes = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Unavailable(
                            WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
                        ),
                        nowEpochMillis = WeatherTestFixtures.DEFAULT_NOW_MILLIS
                    ),
                    onClose = { closes += 1 },
                    onRetry = { retries += 1 },
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("UTC")
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DONE).performClick()
        assertThat(retries).isEqualTo(1)
        assertThat(closes).isEqualTo(1)
    }

    @Test
    fun staleCachedPlaceForecastShowsAgeAndRecoversOnSameScreenAfterFailedRefresh() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        var online = false
        val weatherRepo = toggleableStalePlaceRepository(now) { online }
        val viewModel = PlaceWeatherDetailViewModel(
            place = place,
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings(distanceUnit = DistanceUnit.METRIC)),
            clock = TestClock(Instant.ofEpochMilli(now))
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                PlaceWeatherDetailRoute(place = place, onClose = {}, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .assertIsDisplayed()
            .assertTextContains("12°", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_AGE)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)

        online = true
        weatherRepo.placeDescription = WeatherPlaceDescription(
            cityName = "Budapest V.",
            timeZoneId = "Europe/Budapest"
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("22°", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_AGE)
            .performScrollTo()
            .assertTextContains("0 seconds", substring = true)
        assertThat(weatherRepo.placeForecastRequests).containsExactly(place, place)
    }

    private fun toggleableStalePlaceRepository(now: Long, isOnline: () -> Boolean): FakeWeatherRepository {
        val staleSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(45).toMillis(),
            temperatureCelsius = 12.0
        )
        val freshSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now,
            temperatureCelsius = 22.0
        )
        return FakeWeatherRepository().apply {
            placeForecastFlow = { requested ->
                flow {
                    val cachedReading = WeatherBadgeState.Reading(staleSnapshot, requested)
                    emit(PlaceForecastState(cachedReading, WeatherRefreshStatus.REFRESHING))
                    if (isOnline()) {
                        emit(
                            PlaceForecastState(
                                badgeState = WeatherBadgeState.Reading(freshSnapshot, requested),
                                refreshStatus = WeatherRefreshStatus.IDLE
                            )
                        )
                    } else {
                        emit(PlaceForecastState(cachedReading, WeatherRefreshStatus.FAILED))
                    }
                }
            }
        }
    }

    @Test
    fun staleCachedReadingOffersAccessibleRefreshActionAtLargeFontScale() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val staleSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - Duration.ofMinutes(45).toMillis()
        )
        var retries = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                OpenHikesTheme(dynamicColor = false) {
                    WeatherDetailScreen(
                        uiState = WeatherDetailUiState(
                            badgeState = WeatherBadgeState.Reading(
                                staleSnapshot,
                                WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
                            ),
                            forecastTimeZoneId = "Europe/Budapest",
                            distanceUnit = DistanceUnit.METRIC,
                            nowEpochMillis = now,
                            refreshStatus = WeatherRefreshStatus.IDLE
                        ),
                        onClose = {},
                        onRetry = { retries += 1 },
                        onOpenUrl = {},
                        locale = Locale.US,
                        readerZoneId = ZoneId.of("Europe/Budapest")
                    )
                }
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()
        assertThat(retries).isEqualTo(1)
    }
}
