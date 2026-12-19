package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.toSize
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
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
        composeRule.onNodeWithTag(WatchTestTags.DISTANCE).assert(hasTextEqualTo("1.5\u00A0mi"))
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

    /**
     * A Stop a phone launch that could not open its saved hikes kept rather than saved: the hike
     * has ended on the phone, and the note says it was kept, not saved, until dismissed.
     */
    @Test
    fun aStopThePhoneKeptToSaveLaterSaysSoUnderTheEndedHike() {
        show(
            held(WatchPhoneRecordingState.IDLE)
                .copy(wait = WatchCommandWait(refusal = WatchCommandRefusal.KEPT_UNSAVED))
        )

        composeRule.onNodeWithText("No hike on your phone").assertIsDisplayed()
        scrollTo(hasTestTag(WatchTestTags.REFUSAL))
        composeRule.onNodeWithTag(WatchTestTags.REFUSAL)
            .assert(hasTextEqualTo("Your phone couldn’t open its saved hikes, so it kept this hike to save later."))
        composeRule.onNodeWithText("Dismiss").performClick()
        assertThat(acknowledged).isEqualTo(1)
    }

    /**
     * A glance at the wrist, with no scroll, on the smallest round watch at the largest font: the
     * clock and the distance, and Pause and Stop whole inside the round screen.
     */
    @Test
    @Config(qualifiers = "w192dp-h192dp-round-watch")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aGlanceOnASmallWatchShowsTheClockTheDistanceAndBothButtons() {
        RuntimeEnvironment.setFontScale(LARGEST_FONT_SCALE)
        show(held(WatchPhoneRecordingState.PAUSED))

        val screen = composeRule.onRoot().fetchSemanticsNode().size
        val radius = screen.width / 2f
        val center = Offset(radius, screen.height / 2f)
        for (tag in listOf(WatchTestTags.CLOCK, WatchTestTags.DISTANCE)) {
            val bounds = unclippedBounds(tag)
            assertWithMessage("$tag at $bounds on a $screen screen")
                .that(bounds.top >= 0f && bounds.bottom <= screen.height)
                .isTrue()
        }
        for (tag in listOf(WatchTestTags.PRIMARY_BUTTON, WatchTestTags.STOP_BUTTON)) {
            val bounds = unclippedBounds(tag)
            val reach = (bounds.center - center).getDistance() + bounds.minDimension / 2f
            assertWithMessage("$tag at $bounds on a $screen screen").that(reach).isAtMost(radius)
        }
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

    /** Where the node is laid out, including any part the list or the screen cuts off. */
    private fun unclippedBounds(tag: String): Rect {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return Rect(node.positionInRoot, node.size.toSize())
    }

    private fun scrollTo(matcher: SemanticsMatcher) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
    }

    private fun hasTextEqualTo(text: String) = SemanticsMatcher.expectValue(
        SemanticsProperties.Text,
        listOf(androidx.compose.ui.text.AnnotatedString(text))
    )

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f
    }
}
