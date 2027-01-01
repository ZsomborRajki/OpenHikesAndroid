package app.openhikes.feature.recording

import android.app.Application
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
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
import org.robolectric.annotation.GraphicsMode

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

    @Test
    @Config(qualifiers = "de-w360dp-h640dp-port", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: a button is as wide as its label.
    fun everyButtonIsReadableInGermanAtTheLargestFont() =
        assertEveryButtonIsReadable("Speichern wiederholen", "Verwerfen", "Erneut versuchen", "Schließen")

    @Test
    @Config(qualifiers = "nl-w360dp-h640dp-port", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths: a button is as wide as its label.
    fun everyButtonIsReadableInDutchAtTheLargestFont() =
        assertEveryButtonIsReadable("Probeer opnieuw te bewaren", "Verwijder", "Probeer opnieuw", "Sluit")

    private fun assertEveryButtonIsReadable(retrySave: String, discard: String, tryAgain: String, dismiss: String) {
        var canRetrySave by mutableStateOf(true)
        show(RecordingFailure.LocationUnavailable) { canRetrySave }
        listOf(retrySave, discard).forEach(::assertReadable)

        canRetrySave = false
        listOf(tryAgain, dismiss).forEach(::assertReadable)
    }

    /** A label wider than the card wraps between its words, never inside one. */
    private fun assertReadable(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(label)
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val lines = (0 until layout.lineCount).map { line ->
            label.substring(layout.getLineStart(line), layout.getLineEnd(line)).trim()
        }
        assertThat(lines.flatMap { it.split(" ") }).containsExactlyElementsIn(label.split(" ")).inOrder()
    }

    private fun show(failure: RecordingFailure, canRetrySave: () -> Boolean = { false }) {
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
                            canRetrySave = canRetrySave()
                        ),
                        onAction = {}
                    )
                }
            }
        }
    }
}
