package app.openhikes.feature.hikes

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.WatchTrailSendOutcome
import app.openhikes.core.testing.android.FakeWatchTrailSender
import app.openhikes.core.testing.android.RecordingHapticFeedback
import app.openhikes.core.ui.haptics.InteractionHapticsEffect
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** *Send to Watch*: shown only with a watch in reach, one send at a time, its outcome read aloud once. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class HikeWatchSendTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val feedback = RecordingHapticFeedback()
    private val sender = FakeWatchTrailSender()
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val watchSend = HikeWatchSend(HikeId("h1"), sender, scope)

    private fun setButton() {
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides feedback) {
                InteractionHapticsEffect(watchSend.haptics)
                OpenHikesTheme {
                    val state by watchSend.state.collectAsStateWithLifecycle()
                    HikeSendToWatchButton(state = state, onSend = watchSend::send)
                }
            }
        }
    }

    @Test
    fun aPhoneWithNoWatchShowsNoButton() {
        setButton()

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON).assertDoesNotExist()
    }

    @Test
    fun aSendRunsOnceAndSaysHowItWent() {
        setButton()
        sender.setWatchNearby(true)

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON).performClick()
        watchSend.send()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON).assertIsNotEnabled()
        assertThat(sender.sentHikeIds).containsExactly(HikeId("h1"))
        assertThat(feedback.types).isEmpty()

        sender.answer(WatchTrailSendOutcome.UNREACHABLE)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_STATUS)
            .assertTextEquals("Couldn’t reach your watch. Open OpenHikes on it and try again.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        assertThat(feedback.types).containsExactly(HapticFeedbackType.Reject)
        sender.nextOutcome = WatchTrailSendOutcome.SENT
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_STATUS)
            .assertTextEquals(
                "Sent to your watch. Follow it there, even without your phone. " +
                    "The map follows while your phone is nearby."
            )
        // Even a second immediate success is a new send.
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SEND_TO_WATCH_BUTTON).performClick()
        composeRule.waitForIdle()
        assertThat(feedback.types).containsExactly(
            HapticFeedbackType.Reject,
            HapticFeedbackType.Confirm,
            HapticFeedbackType.Confirm
        ).inOrder()
    }
}
