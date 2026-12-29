package app.openhikes.feature.weather

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WeatherChipTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun idleStateRendersNoChip() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherChip(
                    state = WeatherBadgeState.Idle,
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {}
                )
            }
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).assertDoesNotExist()
    }

    @Test
    fun freshReadingRendersTemperatureWithMatchedTalkBackSemanticsAndInvokesClick() {
        var clicks = 0
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 12.0)
        val subject = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Budapest")

        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherChip(
                    state = WeatherBadgeState.Reading(snapshot, subject),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = { clicks += 1 },
                    nowEpochMillisProvider = { now }
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Weather in Budapest")
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "12 degrees Celsius, Partly Cloudy")
            )
            .performClick()
        composeRule.onNodeWithText("12°").assertIsDisplayed()
        // The release journey reads the chip through Android's accessibility hierarchy.
        // Keep the temperature directly under the tagged button, even with its larger hit area.
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP, useUnmergedTree = true)
            .assert(hasAnyChild(hasText("12°")))
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun aReadingAboutSomewhereElseShowsNoTemperatureAndOpensTheTrailsOwnForecast() {
        val trail = WeatherSubject.Trail(WeatherTestFixtures.BUDAPEST_COORDINATE, HikeId("h1"), "Buda Hills")
        val opened = showSlot(about = trail)

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
            .assertIsDisplayed()
            .assertContentDescriptionEquals("Trail weather")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()

        composeRule.onNodeWithText("12°").assertDoesNotExist()
        assertThat(opened).containsExactly(trail)
    }

    @Test
    fun aTrailsReadingFollowsTheHikerAndOpensTheForecastOfTheReadingShown() {
        val start = WeatherSubject.Trail(WeatherTestFixtures.BUDAPEST_COORDINATE, HikeId("h1"), "Buda Hills")
        val opened = showSlot(about = start, reading = start.moved(WeatherTestFixtures.THUMSEE_COORDINATE))

        composeRule.onNodeWithText("12°").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
        assertThat(opened).containsExactly(null)
    }

    @Test
    fun aPreviewedPlaceOpensItsOwnForecastWithoutShowingAnotherTrailsTemperature() {
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Buda Hills")
        val trail = WeatherSubject.Trail(WeatherTestFixtures.THUMSEE_COORDINATE, HikeId("h1"), "Lakeside")
        val opened = showSlot(about = place, reading = trail)

        composeRule.onNodeWithText("12°").assertDoesNotExist()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).assertIsDisplayed().performClick()
        assertThat(opened).containsExactly(place)
    }

    @Test
    fun aPreviewedPlaceShowsItsReadingAndOpensItsOwnForecast() {
        val place = WeatherSubject.Place(WeatherTestFixtures.BUDAPEST_COORDINATE, "Buda Hills")
        val opened = showSlot(about = place, reading = place)

        composeRule.onNodeWithText("12°").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
        assertThat(opened).containsExactly(place)
    }

    /** The chip on a sheet about [about] while the app's one reading is about [reading]. */
    private fun showSlot(
        about: WeatherSubject,
        reading: WeatherSubject = WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)
    ): List<WeatherSubject?> {
        val opened = mutableListOf<WeatherSubject?>()
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 12.0)
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherChipSlot(
                    badgeStateFlow = MutableStateFlow(WeatherBadgeState.Reading(snapshot, reading)),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onOpenForecast = { opened += it },
                    about = about,
                    nowEpochMillisProvider = { now }
                )
            }
        }
        return opened
    }

    @Test
    fun resumingAfterSleepRechecksAnUnchangedReadingAgainstWallTime() {
        var now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now, temperatureCelsius = 12.0)
        val reading = WeatherBadgeState.Reading(snapshot, WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE))
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherChip(
                    state = reading,
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {},
                    nowEpochMillisProvider = { now }
                )
            }
        }
        val chip = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
        chip.assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "12 degrees Celsius, Partly Cloudy")
        )
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        now += 45L * 60L * 1_000L
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        chip.assert(
            SemanticsMatcher("updated age after sleep") { node ->
                node.config.getOrElse(SemanticsProperties.StateDescription) { "" }
                    .contains("last updated 45 minutes ago")
            }
        )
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
                WeatherChip(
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

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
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
    fun unavailableChipDisplaysAndSpeaksNotAvailable() {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                WeatherChip(
                    state = WeatherBadgeState.Unavailable(WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE)),
                    temperatureUnit = TemperatureUnit.CELSIUS,
                    onClick = {}
                )
            }
        }

        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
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
                WeatherChip(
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
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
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
                WeatherChip(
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
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "18 degrees Celsius, Clear"
                )
            )
    }
}
