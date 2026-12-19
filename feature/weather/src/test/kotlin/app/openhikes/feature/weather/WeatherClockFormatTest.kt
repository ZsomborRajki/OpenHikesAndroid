package app.openhikes.feature.weather

import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WeatherClockFormatTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = RuntimeEnvironment.getApplication()
    private val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)

    @After
    fun restoreClockSetting() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
    }

    @Test
    fun weatherDetailRefreshesHourlyStripSpokenHoursAndDaylightTimesOnReturnFromChangedSetting() {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")
        // 14:10 in Tokyo (UTC+9) is 22:10 previous day in Los Angeles.
        // Next hourly slots are 15:00 and 16:00 in Tokyo; sunrise is 06:00 and sunset is 20:00 in Tokyo.
        val now = Instant.parse("2025-06-15T05:10:00Z")
        val tokyoZone = ZoneId.of("Asia/Tokyo")
        val losAngelesZone = ZoneId.of("America/Los_Angeles")
        val tokyo = WeatherSubject.Place(GeoCoordinate(latitude = 35.6762, longitude = 139.6503), "Tokyo")
        val snapshot = WeatherTestFixtures.snapshot(
            nowEpochMillis = now.toEpochMilli(),
            zoneIdString = tokyoZone.id
        )
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                OpenHikesTheme(dynamicColor = false) {
                    WeatherDetailScreen(
                        uiState = WeatherDetailUiState(
                            badgeState = WeatherBadgeState.Reading(snapshot, tokyo),
                            forecastTimeZoneId = tokyoZone.id,
                            distanceUnit = DistanceUnit.METRIC,
                            nowEpochMillis = now.toEpochMilli()
                        ),
                        onClose = {},
                        onRetry = {},
                        onOpenUrl = {},
                        locale = Locale.US,
                        readerZoneId = losAngelesZone
                    )
                }
            }
        }

        val hourlyStrip = composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_HOURLY)
        hourlyStrip.performScrollTo().assertIsDisplayed()
        hourlyStrip.onChildren()[0].assertContentDescriptionEquals("Now")
        hourlyStrip.onChildren()[1].assertContentDescriptionEquals("3 PM")
        hourlyStrip.onChildren()[2].assertContentDescriptionEquals("4 PM")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNRISE)
            .performScrollTo()
            .assertTextContains("6:00", substring = true)
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNSET)
            .performScrollTo()
            .assertTextContains("8:00", substring = true)

        // Simulate leaving the app to System Settings, enabling 24-hour format, and returning without process restart.
        composeRule.runOnIdle {
            lifecycleOwner.setState(Lifecycle.State.CREATED)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            lifecycleOwner.setState(Lifecycle.State.RESUMED)
        }
        composeRule.waitForIdle()

        hourlyStrip.performScrollTo().assertIsDisplayed()
        hourlyStrip.onChildren()[0].assertContentDescriptionEquals("Now")
        hourlyStrip.onChildren()[1].assertContentDescriptionEquals("15")
        hourlyStrip.onChildren()[2].assertContentDescriptionEquals("16")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNRISE)
            .performScrollTo()
            .assertTextContains("06:00")
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_DETAIL_SUNSET)
            .performScrollTo()
            .assertTextContains("20:00")
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply { currentState = initialState }

        override val lifecycle: Lifecycle
            get() = registry

        fun setState(state: Lifecycle.State) {
            registry.currentState = state
        }
    }
}
