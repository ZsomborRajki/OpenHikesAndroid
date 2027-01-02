package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class WeatherJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var hikerPositionFeed: HikerPositionFeed

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun hidesTheWeatherChipInUnrelatedUiTests() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        }
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.APP_ROOT))
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).assertDoesNotExist()
        }
    }

    @Test
    fun theHomeSheetsWeatherChipOpensAHalfHeightForecastAndClosesBackToWhereTheSheetWas() {
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.SEEDED)).use { scenario ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            val restingTop = sheetTop()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP)
                .assertIsDisplayed()
                .performClick()

            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // The sheet rises to half height, with the weather now in sight and the map above it.
            val screen = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
            val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
            assertThat(sheet.top.value).isGreaterThan(screen.height.value * QUARTER)
            assertThat(sheet.top.value).isLessThan(screen.height.value * THREE_QUARTERS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_CONDITIONS).assertIsDisplayed()
            composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAY).assertCountEquals(7)
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_WIND).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DAYLIGHT).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_ATTRIBUTION).performScrollTo().assertIsDisplayed()

            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DONE).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) { sheetTop() == restingTop }

            // Android's Back leaves the sheet where Close does.
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) { sheetTop() < restingTop }
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) { sheetTop() == restingTop }
        }
    }

    private fun sheetTop(): Dp = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top

    @Test
    @Config(qualifiers = "+en-rUS")
    fun theChipFollowsTheTemperatureUnitWhileTheHomeScreenIsUp() {
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.SEEDED)).use { _ ->
            composeRule.waitUntilExactlyOneExists(chipSpeaking("Fahrenheit"), timeoutMillis = JOURNEY_WAIT_MILLIS)

            // The unit is the phone's own regional setting.
            RuntimeEnvironment.setQualifiers("+en-rGB")
            ApplicationProvider.getApplicationContext<Context>().sendBroadcast(Intent(Intent.ACTION_LOCALE_CHANGED))

            composeRule.waitUntilExactlyOneExists(chipSpeaking("Celsius"), timeoutMillis = JOURNEY_WAIT_MILLIS)
        }
    }

    @Test
    fun weatherForecastOpensOverHikeDetailAndReturnsCleanlyToUnderlyingHike() {
        val intent = weatherIntent(WeatherLaunchScenarios.SEEDED).apply {
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        }
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            composeRule.onNodeWithText("Thumsee Loop", substring = true).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // The hike's own sheet carries the chip, about the hike rather than the hiker.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP) and hasContentDescription("Trail weather"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).assertIsDisplayed().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DONE).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertIsDisplayed()
        }
    }

    @Test
    fun myLocationBringsTheHomeChipBackFromAFarHikeToTheHiker() {
        val intent = weatherIntent(WeatherLaunchScenarios.SEEDED).apply {
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        }
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            awaitChip("Current weather")
            (hikerPositionFeed as FakeHikerPositionFeed).emit(
                HikerPosition(WeatherTestFixtures.VIENNA_COORDINATE, accuracyMeters = 8.0, headingDegrees = null)
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_HIKER_POSITION),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_LIST),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            composeRule.onNodeWithText("Thumsee Loop", substring = true).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            awaitChip("Trail weather")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            awaitChip("Trail weather")

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON).performClick()

            awaitChip("Current weather")
        }
    }

    private fun awaitChip(label: String) = composeRule.waitUntilExactlyOneExists(
        hasTestTag(OpenHikesTestTags.WEATHER_CHIP) and hasContentDescription(label),
        timeoutMillis = JOURNEY_WAIT_MILLIS
    )

    @Test
    fun alertsScenarioRendersActiveWeatherWarnings() {
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.ALERTS)).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onAllNodesWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERT).assertCountEquals(2)
        }
    }

    @Test
    fun unavailableScenarioRendersRetryableOutageState() {
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.UNAVAILABLE)).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_UNAVAILABLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertIsDisplayed()
        }
    }

    @Test
    fun staleScenarioRendersHonestAlertsUnavailableAndAgeStatus() {
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.STALE)).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_REFRESH_STATUS).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_RETRY).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_ALERTS_UNAVAILABLE)
                .performScrollTo()
                .assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_UPDATED)
                .performScrollTo()
                .assertIsDisplayed()
        }
    }

    @Test
    fun settingsAboutDisplaysOpenMeteoWeatherAttributionAndLandscapeSidePanelHostsForecast() {
        RuntimeEnvironment.setQualifiers("w840dp-h420dp-land")
        ActivityScenario.launch<MainActivity>(weatherIntent(WeatherLaunchScenarios.SEEDED)).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_CHIP),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // Open weather inside docked landscape side panel.
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_DONE).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            // Verify Open-Meteo credit in Settings About.
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_ABOUT).performScrollTo().performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_CREDIT_LINK).performScrollTo().assertIsDisplayed()
        }
    }

    private fun chipSpeaking(unit: String): SemanticsMatcher = hasTestTag(OpenHikesTestTags.WEATHER_CHIP) and
        SemanticsMatcher("speaks degrees $unit") { node ->
            unit in node.config.getOrElse(SemanticsProperties.StateDescription) { "" }
        }

    private fun weatherIntent(scenario: String): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_WEATHER, scenario)
        }
    }

    private companion object {
        const val QUARTER = 0.25f
        const val THREE_QUARTERS = 0.75f
    }
}
