package app.openhikes.feature.recording

import android.app.Application
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.model.RecordingFailure
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the recording screen offers once something failed. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port")
class RecordingFailureBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun withoutLocationItOpensAndroidsPageForTheApp() {
        show(RecordingFailure.LocationDenied)

        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_OPEN_SETTINGS_BUTTON).performClick()

        val application = ApplicationProvider.getApplicationContext<Application>()
        val opened = shadowOf(application).nextStartedActivity
        assertThat(opened.action).isEqualTo(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        assertThat(opened.data?.schemeSpecificPart).isEqualTo(application.packageName)
    }

    @Test
    fun withApproximateLocationOnlyItOffersSettingsToo() {
        show(RecordingFailure.PreciseLocationRequired)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_OPEN_SETTINGS_BUTTON).assertExists()
    }

    @Test
    fun aFailureAndroidsSettingsCannotHelpDoesNotOfferThem() {
        show(RecordingFailure.LocationUnavailable)
        composeRule.onNodeWithTag(OpenHikesTestTags.RECORDING_OPEN_SETTINGS_BUTTON).assertDoesNotExist()
    }

    private fun show(failure: RecordingFailure, canRetrySave: Boolean = false) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                // The sheet's own margins.
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    RecordingFailureBanner(
                        failure = failure,
                        session = RecordingSessionState(
                            phase = RecordingPhase.FAILED,
                            sessionId = "rec-1",
                            failure = failure,
                            canRetrySave = canRetrySave
                        ),
                        onAction = {}
                    )
                }
            }
        }
    }
}
