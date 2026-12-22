package app.openhikes.feature.weather

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.common.weather.OpenMeteoResponseDecoder
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.PlaceForecastState
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.UserSettings
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherRefreshStatus
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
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
class WeatherMissingFieldsPresentationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun minimalOpenMeteoResponseShowsTemperatureAndConditionsUnavailableWithoutInventedMetrics() {
        val now = 1_750_000_000_000L
        val snapshot = OpenMeteoResponseDecoder.decode("""{"current":{"time":1750000000,"temperature_2m":12.4}}""")
        setDetailScreen(snapshot, now, WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE))

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "12 degrees Celsius, Conditions unavailable"
                )
            )
        composeRule.onNodeWithText("12°").assertIsDisplayed()
        composeRule.onNodeWithText("Conditions unavailable").assertIsDisplayed()

        listOf(
            "Clear", "Overcast", "Feels like", "UV index", "Humidity", "Dew point",
            "Visibility", "Cloud cover", "Pressure", "Precipitation", "Wind",
            "Next hours", "Next days", "Daylight"
        ).forEach { composeRule.onNodeWithText(it).assertDoesNotExist() }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UPDATED)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun partialForecastWithExplicitNullsShortHourlyAndUnrecognizedCodeShowsOnlyRealData() {
        val t0 = 1_750_000_000L
        val payload = """
            {
              "timezone": "UTC",
              "current": {
                "time": ${t0 + 3_600L}, "temperature_2m": 12.4, "relative_humidity_2m": 72.0,
                "apparent_temperature": null, "weather_code": 999, "cloud_cover": null,
                "pressure_msl": 1011.5, "precipitation": null,
                "wind_speed_10m": null, "wind_direction_10m": null
              },
              "hourly": {
                "time": [$t0, ${t0 + 3_600L}, ${t0 + 7_200L}], "temperature_2m": [11.0, 12.4, 14.0],
                "weather_code": [61], "uv_index": [4.0], "visibility": [12000.0]
              },
              "daily": {
                "time": [1749945600, 1750032000], "weather_code": [999, 63],
                "temperature_2m_max": [16.0, 18.0], "temperature_2m_min": [8.0, 10.0]
              }
            }
        """.trimIndent()
        val snapshot = OpenMeteoResponseDecoder.decode(payload)
        setDetailScreen(
            snapshot,
            (t0 + 3_600L) * 1_000L,
            WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        )

        composeRule.onNodeWithText("Conditions unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Clear").assertDoesNotExist()
        composeRule.onNodeWithText("Overcast").assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("14°").assertIsDisplayed()
        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY).assertCountEquals(2)
        assertMetricTileState("Humidity", "72%")
        assertMetricTileState("Dew point", "7 degrees Celsius")
        assertMetricTileState("Pressure", "1,012 hPa")
        listOf("Feels like", "UV index", "Visibility", "Cloud cover", "Precipitation").forEach {
            composeRule.onNodeWithContentDescription(it).assertDoesNotExist()
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND).assertDoesNotExist()
    }

    @Test
    fun genuineClearCalmReadingDisplaysMeasuredZeroMeasurements() {
        val currentSec = 1_750_000_000L
        val payload = """
            {
              "timezone": "UTC",
              "current": {
                "time": $currentSec, "interval": 900, "temperature_2m": 18.0,
                "relative_humidity_2m": 50.0, "apparent_temperature": 18.0, "is_day": 1,
                "precipitation": 0.0, "weather_code": 0, "cloud_cover": 0.0,
                "pressure_msl": 1020.0, "wind_speed_10m": 0.0, "wind_direction_10m": 0.0
              },
              "hourly": {
                "time": [$currentSec], "temperature_2m": [18.0], "precipitation_probability": [0.0],
                "weather_code": [0], "visibility": [20000.0], "uv_index": [0.0], "is_day": [1]
              }
            }
        """.trimIndent()
        setDetailScreen(
            OpenMeteoResponseDecoder.decode(payload),
            currentSec * 1_000L,
            WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
        )

        composeRule.onNodeWithText("Clear").assertIsDisplayed()
        assertMetricTileState("UV index", "0 Low")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "0 km/h N"))
        composeRule.onNodeWithText("0 km/h").assertIsDisplayed()
        composeRule.onNodeWithText("0° N").assertIsDisplayed()
        assertMetricTileState("Cloud cover", "0%")
        assertMetricTileState("Precipitation", "0 mm/h")
    }

    @Test
    fun unusableCoreRefreshRetainsAgedValidReadingWithRetryAndRecoversOnValidResponse() {
        val initialSec = 1_750_000_000L
        val nowMillis = initialSec * 1_000L + Duration.ofMinutes(45).toMillis()
        val cachedSnapshot = OpenMeteoResponseDecoder.decode(
            """{"current":{"time":$initialSec,"temperature_2m":12.4}}"""
        )
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")
        var payloadJson = """{"current":{"time":${initialSec + 2_700L},"temperature_2m":null}}"""
        val weatherRepo = FakeWeatherRepository().apply {
            placeForecastFlow = { requested ->
                flow {
                    val cachedReading = WeatherBadgeState.Reading(cachedSnapshot, requested)
                    emit(PlaceForecastState(cachedReading, WeatherRefreshStatus.REFRESHING))
                    val decoded = runCatching { OpenMeteoResponseDecoder.decode(payloadJson) }
                    val next = decoded.fold(
                        onSuccess = {
                            PlaceForecastState(WeatherBadgeState.Reading(it, requested), WeatherRefreshStatus.IDLE)
                        },
                        onFailure = { PlaceForecastState(cachedReading, WeatherRefreshStatus.FAILED) }
                    )
                    emit(next)
                }
            }
        }
        val viewModel = PlaceWeatherDetailViewModel(
            savedState = SavedStateHandle(),
            place = place,
            weatherRepository = weatherRepo,
            userSettingsRepository = FakeUserSettingsRepository(UserSettings()),
            clock = TestClock(Instant.ofEpochMilli(nowMillis))
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) { PlaceWeatherDetailRoute(place, onClose = {}, viewModel = viewModel) }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("12°").assertIsDisplayed()
        composeRule.onNodeWithText("Conditions unavailable").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS)
            .assertIsDisplayed()
            .assertTextContains("45 minutes", substring = true)

        payloadJson =
            """{"current":{"time":${initialSec + 2_700L},"temperature_2m":19.0,"weather_code":0,"is_day":1}}"""
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("19°").assertIsDisplayed()
        composeRule.onNodeWithText("Clear").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()
    }

    private fun setDetailScreen(snapshot: WeatherSnapshot, nowEpochMillis: Long, subject: WeatherSubject) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot, subject),
                        units = RegionalUnits(),
                        nowEpochMillis = nowEpochMillis
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("UTC")
                )
            }
        }
    }

    private fun assertMetricTileState(contentDescription: String, expectedState: String) {
        composeRule.onNodeWithContentDescription(contentDescription)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedState))
    }
}
