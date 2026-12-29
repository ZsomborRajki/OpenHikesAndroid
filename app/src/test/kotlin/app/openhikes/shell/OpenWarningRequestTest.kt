package app.openhikes.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.testing.WeatherTestFixtures
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenWarningRequestTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun twoRequestsForTheSameForecastAreBothAnsweredEvenIfTheShellNeverSeesNull() {
        val warning = OpenedWeatherWarning(
            alert = WeatherTestFixtures.severeAlert(),
            origin = WeatherAlertOrigin(WeatherTestFixtures.THUMSEE_COORDINATE, WeatherTestFixtures.DEFAULT_NOW_MILLIS)
        )
        val events = mutableListOf<String>()
        var request by mutableStateOf(OpenWarningRequest(warning) { events.add("first shown") })
        composeRule.setContent {
            OpenScreensOnRequest(
                requests = ShellExternalNavRequests(openWarningRequest = request),
                onOpenTrailMaker = {},
                onOpenForecast = { events.add("opened") }
            )
        }

        // StateFlow can conflate the cleared request with the next tap.
        composeRule.runOnIdle { request = OpenWarningRequest(warning) { events.add("second shown") } }
        composeRule.waitForIdle()
        assertThat(events).containsExactly("opened", "first shown", "opened", "second shown").inOrder()
    }
}
