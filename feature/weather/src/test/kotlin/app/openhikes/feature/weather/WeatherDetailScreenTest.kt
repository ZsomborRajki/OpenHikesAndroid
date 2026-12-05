package app.openhikes.feature.weather

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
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
}
