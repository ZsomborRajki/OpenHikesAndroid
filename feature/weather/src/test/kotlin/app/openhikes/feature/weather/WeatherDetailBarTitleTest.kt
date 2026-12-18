package app.openhikes.feature.weather

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.testing.android.recomposition.ComposableRunWatch
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The place name fades into the forecast's bar once the large title has scrolled under it. The
 * fade is drawn, not composed: the bar runs once to turn the title on, not once a frame.
 */
@RunWith(RobolectricTestRunner::class)
class WeatherDetailBarTitleTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var weatherRuns: ComposableRunWatch? = null

    @After
    fun tearDown() {
        weatherRuns?.close()
    }

    @Test
    fun scrollingPastTheLargeTitleFadesTheBarTitleInWithoutComposingTheBarEachFrame() {
        showThumseeForecast()
        composeRule.waitForIdle()

        val weather = ComposableRunWatch.open(WEATHER_PACKAGE).also { watch -> weatherRuns = watch }
        composeRule.onNodeWithTag(OpenHikesTestTags.WEATHER_ATTRIBUTION).performScrollTo()
        composeRule.waitForIdle()
        weather.close()

        assertThat(weather.runs.count { run -> run.startsWith(TOP_BAR) }).isEqualTo(1)
    }

    private fun showThumseeForecast() {
        val now = WeatherTestFixtures.DEFAULT_NOW_MILLIS
        val snapshot = WeatherTestFixtures.snapshot(nowEpochMillis = now)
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
                    onOpenUrl = {},
                    locale = Locale.US,
                    readerZoneId = ZoneId.of(WeatherTestFixtures.BERLIN_ZONE)
                )
            }
        }
    }

    private companion object {
        const val WEATHER_PACKAGE = "app.openhikes.feature.weather."
        const val TOP_BAR = "${WEATHER_PACKAGE}WeatherDetailTopBar ("
    }
}
