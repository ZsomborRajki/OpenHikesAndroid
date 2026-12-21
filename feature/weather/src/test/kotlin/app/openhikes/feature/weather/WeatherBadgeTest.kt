package app.openhikes.feature.weather

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WeatherBadgeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun idleStateRendersNoBadge() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Idle,
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {}
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE).assertDoesNotExist()
    }

    @Test
    fun freshReadingRendersTemperatureWithMatchedTalkBackSemanticsAndInvokesClick() {
        var clicks = 0
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 12.0)
        val subject = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Reading(snapshot, subject),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = { clicks += 1 },
                    nowEpochMillisProvider = { now }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Weather in Budapest")
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "12 degrees Celsius, Partly Cloudy")
            )
            .performClick()
        composeRule.onNodeWithText("12°").assertIsDisplayed()
        // The release journey reads the badge through Android's accessibility hierarchy.
        // Keep the temperature directly under the tagged button, even with its larger hit area.
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE, useUnmergedTree = true)
            .assert(hasAnyChild(hasText("12°")))
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun staleReadingAnnouncesAgeAndUnavailableAnnouncesNotAvailable() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val staleSnapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            capturedAtEpochMillis = now - 45L * 60L * 1_000L,
            temperatureCelsius = 12.0
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Reading(
                        staleSnapshot,
                        WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
                    ),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {},
                    nowEpochMillisProvider = { now }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Current weather")
            .assert(
                SemanticsMatcher("state mentions last updated") { node ->
                    node.config.getOrElse(SemanticsProperties.StateDescription) { "" }
                        .contains("last updated 45 minutes ago")
                }
            )
    }

    @Test
    fun theSpokenAgeOfAStaleReadingMovesOnWhileNothingElseChanges() {
        val capturedAt = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        var now = capturedAt + 45L * MINUTE_MILLIS
        val state = WeatherBadgeState.Reading(
            WeatherTestFixtures.snapshot(nowEpochMillis = now, capturedAtEpochMillis = capturedAt),
            WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = state,
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {},
                    nowEpochMillisProvider = { now }
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE).assert(speaksLastUpdated("45 minutes ago"))

        now += 2L * MINUTE_MILLIS
        composeRule.mainClock.advanceTimeBy(2L * MINUTE_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE).assert(speaksLastUpdated("47 minutes ago"))
    }

    private fun speaksLastUpdated(age: String) = SemanticsMatcher("speaks last updated $age") { node ->
        "last updated $age" in node.config.getOrElse(SemanticsProperties.StateDescription) { "" }
    }

    @Test
    fun unavailableBadgeDisplaysAndSpeaksNotAvailable() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Unavailable(WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Not available"))
    }

    @Test
    fun missingConditionKeepsTemperatureAndSpeaksConditionsUnavailableInsteadOfClearOrOvercast() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            temperatureCelsius = 12.4,
            icon = null,
            conditionCode = null,
            isDaylight = null,
            conditions = WeatherConditions()
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Reading(
                        snapshot,
                        WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
                    ),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {},
                    nowEpochMillisProvider = { now }
                )
            }
        }

        composeRule.onNodeWithText("12°").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "12 degrees Celsius, Conditions unavailable"
                )
            )
    }

    @Test
    fun genuineClearReadingSpeaksClearCondition() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now,
            temperatureCelsius = 18.0,
            icon = WeatherIcon.CLEAR_DAY,
            conditionCode = WeatherConditionCode.CLEAR_SKY,
            isDaylight = true
        )

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherBadge(
                    state = WeatherBadgeState.Reading(
                        snapshot,
                        WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
                    ),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {},
                    nowEpochMillisProvider = { now }
                )
            }
        }

        composeRule.onNodeWithText("18°").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_BADGE)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "18 degrees Celsius, Clear"
                )
            )
    }

    private companion object {
        const val MINUTE_MILLIS = 60_000L
    }
}
