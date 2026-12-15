package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val presses = mutableListOf<WatchRecordingAction>()
    private var acknowledged = 0
    private var screenState by mutableStateOf(WatchPhoneLinkState())

    private fun held(state: WatchPhoneRecordingState, autoPaused: Boolean = false) = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = state,
            elapsedSeconds = 754.0,
            distanceMeters = 2_414.0,
            distanceUnit = DistanceUnit.IMPERIAL,
            trailName = "Thumsee Loop",
            isAutoPaused = autoPaused,
            updatedAtEpochMillis = 1L
        ),
        atMonotonicMillis = 0L
    )

    private fun show(initial: WatchPhoneLinkState) {
        screenState = initial
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    PhoneRecordingScreen(
                        state = screenState,
                        onPress = { presses += it },
                        onAcknowledgeRefusal = { acknowledged += 1 },
                        nowMonotonicMillis = { 0L }
                    )
                }
            }
        }
    }

    @Test
    fun aPausedHikeShowsItsStillClockFiguresAndResume() {
        show(held(WatchPhoneRecordingState.PAUSED, autoPaused = true))

        composeRule.onNodeWithText("Paused on your phone").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.CLOCK)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Time hiking 12:34")))
        composeRule.onNodeWithTag(WatchTestTags.DISTANCE).assert(hasTextEqualTo("1.5 mi"))
        composeRule.onNodeWithText("Thumsee Loop").assertExists()
        scrollTo(hasText("Auto-paused. Recording resumes when you walk on."))

        composeRule.onNodeWithContentDescription("Resume recording on your phone").performClick()
        assertThat(presses).containsExactly(WatchRecordingAction.RESUME)
    }

    @Test
    fun stopAsksBeforeItEndsTheHike() {
        show(held(WatchPhoneRecordingState.RECORDING))

        composeRule.onNodeWithContentDescription("Pause recording on your phone").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Stop recording on your phone").performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        assertThat(presses).isEmpty()

        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()

        assertThat(presses).containsExactly(WatchRecordingAction.STOP)
    }

    @Test
    fun aWaitingPressDisablesEveryButton() {
        val state = held(WatchPhoneRecordingState.RECORDING)
        val (wait, _) = checkNotNull(state.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = "s"))
        show(state.copy(wait = wait))

        composeRule.onNodeWithTag(WatchTestTags.PRIMARY_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).assertIsNotEnabled()
    }

    @Test
    fun aRefusalStaysUntilTheHikerDismissesIt() {
        show(
            held(WatchPhoneRecordingState.RECORDING)
                .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.PHONE_UNREACHABLE))
        )

        scrollTo(hasTestTag(WatchTestTags.REFUSAL))
        composeRule.onNodeWithTag(WatchTestTags.REFUSAL).assert(hasTextEqualTo("Couldn’t reach your phone. Try again."))
        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(acknowledged).isEqualTo(1)

        screenState = held(WatchPhoneRecordingState.RECORDING)
        composeRule.onNodeWithTag(WatchTestTags.REFUSAL).assertDoesNotExist()
    }

    @Test
    fun withoutAHikeTheScreenSaysWhy() {
        show(WatchPhoneLinkState().phoneLost())
        composeRule.onNodeWithText("Phone out of reach").assertIsDisplayed()

        screenState = WatchPhoneLinkState().checking().silent()
        composeRule.onNodeWithText("No hike on your phone").assertIsDisplayed()

        screenState = WatchPhoneLinkState().checking()
        composeRule.onNodeWithText("Checking your phone…").assertExists()
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    private fun hasTextEqualTo(text: String) = SemanticsMatcher.expectValue(
        SemanticsProperties.Text,
        listOf(androidx.compose.ui.text.AnnotatedString(text))
    )
}
