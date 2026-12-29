package app.openhikes.feature.weather

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WeatherWarningScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val juneau = GeoCoordinate(latitude = 58.3019, longitude = -134.4197)

    @Test
    fun warningsNameTheirThreatLevelDropOnceEndedAndAnUncheckedReadingSaysSo() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val ended = WeatherTestFixtures.severeAlert(id = "ended", summary = "Flood Watch", endsAtEpochMillis = now)
        val standing = WeatherTestFixtures.severeAlert(
            id = "standing",
            summary = "Winter Storm Warning",
            source = "NWS Juneau AK",
            endsAtEpochMillis = now + 3_600_000L
        )
        val capturedAt = now - 600_000L
        var snapshot by mutableStateOf(
            WeatherTestFixtures.snapshot(
                nowEpochMillis = now,
                capturedAtEpochMillis = capturedAt,
                alerts = WeatherAlerts.Active(listOf(ended, standing))
            )
        )
        showJuneauSheet({ now }) { snapshot }

        composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertCountEquals(1)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
            .performScrollTo()
            .assertTextContains("Winter Storm Warning")
            .assertTextContains("Severe threat")
            .assertTextContains("Issued by NWS Juneau AK")
        composeRule.onNodeWithText("Flood Watch").assertDoesNotExist()

        // Every warning ended since the reading: nobody has looked for new ones, so it is not "None".
        snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = capturedAt,
            alerts = WeatherAlerts.Active(listOf(ended))
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()

        // Ended by this phone's clock already when NWS listed it as standing: the clock is wrong.
        snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = WeatherAlerts.Active(listOf(ended)))
        composeRule.onNodeWithText("Flood Watch").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()

        // The warning check failed: neither clear nor unwatched.
        snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = null)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED)
            .performScrollTo()
            .assertTextContains("Couldn’t check")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_CLEAR).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE).assertDoesNotExist()
    }

    @Test
    fun aFreshForecastShowsTheAgeOfAStaleWarningCheckUntilRechecked() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val warning = WeatherTestFixtures.severeAlert("storm", endsAtEpochMillis = now + Duration.ofHours(1).toMillis())
        val alerts = WeatherAlerts.Active(listOf(warning))
        val fresh = WeatherTestFixtures.snapshot(nowEpochMillis = now, alerts = null)
        fun carried(age: Duration): WeatherSnapshot {
            val previous = WeatherTestFixtures.snapshot(nowEpochMillis = now - age.toMillis(), alerts = alerts)
            return fresh.keepingStandingAlertsOf(StoredWeatherReading(previous, WeatherSubject.Me(juneau)), juneau, now)
        }

        var snapshot by mutableStateOf(carried(Duration.ofMinutes(5)))
        showJuneauSheet({ now }) { snapshot }
        val age = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE)
        val alert = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT)
        alert.assertTextContains(warning.summary)
        age.assertDoesNotExist()

        snapshot = carried(Duration.ofHours(2))
        age.assertIsDisplayed().assertTextContains("Warnings last checked 2 hours ago")
        alert.assertTextContains(warning.summary)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertDoesNotExist()

        snapshot = fresh.withCheckedAlerts(alerts, juneau)
        age.assertDoesNotExist()
        alert.assertTextContains(warning.summary)
    }

    @Test
    fun theCheckAgeDisappearsWhenTheLastStandingWarningExpires() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val end = now + Duration.ofMinutes(1).toMillis()
        val warning = WeatherTestFixtures.severeAlert("storm", endsAtEpochMillis = end)
        val snapshot = WeatherTestFixtures.snapshot(alerts = null).withCheckedAlerts(
            WeatherAlerts.Active(listOf(warning)),
            juneau,
            checkedAtEpochMillis = now - Duration.ofHours(2).toMillis()
        )
        var time by mutableStateOf(now)
        showJuneauSheet({ time }) { snapshot }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE).assertIsDisplayed()

        time = end
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE).assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_NOT_CHECKED).assertExists()
    }

    private fun showJuneauSheet(now: () -> Long, snapshot: () -> WeatherSnapshot) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Reading(snapshot(), WeatherSubject.Me(juneau)),
                        forecastTimeZoneId = "America/Juneau",
                        units = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT),
                        nowEpochMillis = now()
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of("America/Juneau")
                )
            }
        }
    }

    @Test
    fun aWarningIsShownWithItsLinkWhileThereIsNoForecast() {
        val opened = mutableListOf<String>()
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val warning = OpenedWeatherWarning(
            alert = WeatherTestFixtures.severeAlert("storm-1"),
            origin = WeatherAlertOrigin(WeatherTestFixtures.BUDAPEST_COORDINATE, now - Duration.ofHours(2).toMillis())
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherDetailScreen(
                    uiState = WeatherDetailUiState(
                        badgeState = WeatherBadgeState.Unavailable(
                            WeatherSubject.Place(warning.origin.coordinate, "")
                        ),
                        nowEpochMillis = now,
                        warningWithoutForecast = warning
                    ),
                    onClose = {},
                    onRetry = {},
                    onOpenUrl = { opened += it }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WARNING_CHECK_AGE)
            .assertIsDisplayed()
            .assertTextContains("Warnings last checked 2 hours ago")
        assertThat(opened).containsExactly(warning.alert.detailsUrl)
    }
}
