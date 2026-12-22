package app.openhikes.feature.hikes

import android.app.Application
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The hike's page while its walk waits for Location, which is off on the phone. */
@RunWith(RobolectricTestRunner::class)
class HikeWalkLocationOffTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun itSaysLocationIsOffOffersTheSwitchAndPausesTheWalk() {
        val walk = TrailWalkSessionState(
            walkedHikeId = HikeId("hike-1"),
            phase = TrailWalkPhase.PAUSED,
            isLocationOff = true
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                Column {
                    WalkToggleTopBarButton(phase = walk.controlPhase, enabled = true, onClick = {})
                    HikeActiveWalkCard(
                        phase = checkNotNull(walk.phase),
                        isLocationOff = walk.isLocationOff,
                        tintHex = "#1B7F3B",
                        distanceUnit = DistanceUnit.METRIC,
                        walkProgressFlow = MutableStateFlow(TrailWalkProgressState()),
                        activeSecondsProvider = { 900.0 },
                        onRequestEndWalk = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Location is off").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.LOCATION_OFF_NOTICE).assertIsDisplayed()
        // It goes on by itself, so there is nothing to resume.
        composeRule.onNodeWithText("Pause Hike").assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.LOCATION_OFF_TURN_ON).performClick()
        val opened = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
        assertThat(opened.action).isEqualTo(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
    }
}
