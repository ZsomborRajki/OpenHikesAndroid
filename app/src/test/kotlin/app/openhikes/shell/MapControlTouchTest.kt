package app.openhikes.shell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapOverlayState
import app.openhikes.core.model.WeatherBadgeState
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.testing.WeatherTestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h880dp-port")
class MapControlTouchTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun tapsOutsideTheVisibleButtonsStillHitTheControlsInsteadOfTheMap() {
        var mapTaps = 0
        var modesTaps = 0
        var weatherTaps = 0
        val weather = MapWeatherChromeState(
            badgeStateFlow = MutableStateFlow(
                WeatherBadgeState.Unavailable(WeatherSubject.Me(WeatherTestFixtures.THUMSEE_COORDINATE))
            ),
            onOpenWeather = { weatherTaps++ },
            nowEpochMillisProvider = { WeatherTestFixtures.DEFAULT_NOW_MILLIS }
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Box {
                    val sheetTop = with(LocalDensity.current) { 720.dp.toPx() }
                    Box(modifier = Modifier.fillMaxSize().clickable { mapTaps++ })
                    MapFloatingControls(
                        shellLayout = ShellLayout.BOTTOM_SHEET,
                        sheetDetent = SheetDetent.PEEK,
                        sheetTopOffsetProvider = { sheetTop },
                        sidePanelEdge = 0.dp,
                        overlayState = MapOverlayState(),
                        showAttributionDialog = false,
                        onOpenMapModes = { modesTaps++ },
                        onOpenAttributionDialog = {},
                        onDismissAttributionDialog = {},
                        onOpenUrl = {},
                        weatherChrome = weather
                    )
                }
            }
        }

        // An expanded touch area can lose to an exact hit on the map below it. A semantic
        // click at the center would miss that regression, even with the right layout bounds.
        listOf(OpenHikesTestTags.MAP_MODES_BUTTON, OpenHikesTestTags.WEATHER_BADGE).forEach { tag ->
            composeRule.onNodeWithTag(tag)
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performTouchInput { click(Offset(center.x, 2.dp.toPx())) }
        }
        listOf(OpenHikesTestTags.MAP_MY_LOCATION_BUTTON, OpenHikesTestTags.RECORD_BUTTON).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        }
        composeRule.runOnIdle {
            assertThat(mapTaps).isEqualTo(0)
            assertThat(modesTaps).isEqualTo(1)
            assertThat(weatherTaps).isEqualTo(1)
        }
    }
}
