package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.ui.PhoneRecordingWireHarness.Companion.SESSION_A
import app.openhikes.wear.ui.PhoneRecordingWireHarness.Companion.SESSION_B
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Presses passed through [PhoneRecordingViewModel] keep the recording token that was last composed,
 * never retargeting to a newer reading that arrived in [PhoneRecordingRepository] before the press.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class PhoneRecordingViewModelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pauseUsesDisplayedTokenEvenWhenANewerRecordingArrivesBeforeThePress() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        val displayed = harness.repository.state.value
        mountFrozen(harness) { displayed }

        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        assertThat(harness.repository.state.value.held?.recording?.recordingToken).isEqualTo(SESSION_B)

        composeRule.onNodeWithTag(WatchTestTags.PRIMARY_BUTTON).performClick()

        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    @Test
    fun resumeUsesDisplayedTokenEvenWhenANewerRecordingArrivesBeforeThePress() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.PAUSED, SESSION_A)
        val displayed = harness.repository.state.value
        mountFrozen(harness) { displayed }

        harness.deliver(WatchPhoneRecordingState.PAUSED, SESSION_B)
        assertThat(harness.repository.state.value.held?.recording?.recordingToken).isEqualTo(SESSION_B)

        composeRule.onNodeWithTag(WatchTestTags.PRIMARY_BUTTON).performClick()

        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.RESUME)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    @Test
    fun stopConfirmUsesDisplayedTokenEvenWhenANewerRecordingArrivesBeforeRecomposition() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        val displayed = harness.repository.state.value
        mountFrozen(harness) { displayed }

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()

        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        assertThat(harness.repository.state.value.held?.recording?.recordingToken).isEqualTo(SESSION_B)

        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()

        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    @Test
    fun stopTapBeforeRecompositionNeverOpensConfirmationForReplacementRecording() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        var displayed by mutableStateOf(harness.repository.state.value)
        mountFrozen(harness) { displayed }

        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        displayed = harness.repository.state.value

        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()
    }

    @Test
    fun aLossTheScreenNeverSawDismissesTheQuestionWhenTheSameRecordingReturns() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        var displayed by mutableStateOf(harness.repository.state.value)
        mountFrozen(harness) { displayed }

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()

        harness.repository.phoneReachabilityChanged(isReachable = false)
        harness.advanceTime(1_000L)
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        displayed = harness.repository.state.value

        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()
    }

    @Test
    fun rapidDoubleConfirmSendsOnlyOneStopForA() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()

        val onClick = checkNotNull(
            composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM)
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .action
        )
        composeRule.runOnIdle {
            onClick.invoke()
            onClick.invoke()
        }

        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    private fun mountFrozen(
        harness: PhoneRecordingWireHarness,
        state: () -> app.openhikes.core.model.WatchPhoneLinkState
    ) {
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    PhoneRecordingScreen(
                        state = state(),
                        distanceUnit = DistanceUnit.METRIC,
                        onPress = harness.viewModel::press,
                        onAcknowledgeRefusal = harness.viewModel::acknowledgeRefusal,
                        nowMonotonicMillis = { 0L }
                    )
                }
            }
        }
    }
}
