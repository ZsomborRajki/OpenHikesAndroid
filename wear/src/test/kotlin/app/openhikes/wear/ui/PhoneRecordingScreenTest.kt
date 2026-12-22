package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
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
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.wear.ui.PhoneRecordingWireHarness.Companion.SESSION_A
import app.openhikes.wear.ui.PhoneRecordingWireHarness.Companion.SESSION_B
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

    private val presses = mutableListOf<Pair<WatchRecordingAction, String?>>()
    private var acknowledged = 0
    private var screenState by mutableStateOf(WatchPhoneLinkState())

    private fun held(
        state: WatchPhoneRecordingState,
        autoPaused: Boolean = false,
        token: String? = if (state == WatchPhoneRecordingState.IDLE) null else SESSION_A
    ) = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = state,
            elapsedSeconds = 754.0,
            distanceMeters = 2_414.0,
            distanceUnit = DistanceUnit.IMPERIAL,
            trailName = "Thumsee Loop",
            isAutoPaused = autoPaused,
            updatedAtEpochMillis = 1L,
            recordingToken = token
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
                        onPress = { action, token -> presses += action to token },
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
        assertThat(presses).containsExactly(WatchRecordingAction.RESUME to SESSION_A)
    }

    @Test
    fun stopAsksBeforeItEndsTheHike() {
        show(held(WatchPhoneRecordingState.RECORDING))

        composeRule.onNodeWithContentDescription("Pause recording on your phone").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Stop recording on your phone").performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        assertThat(presses).isEmpty()

        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()

        assertThat(presses).containsExactly(WatchRecordingAction.STOP to SESSION_A)
    }

    @Test
    fun sameSessionUpdatesKeepStopConfirmationOpenAndSendOneStopForA() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()

        harness.deliver(
            state = WatchPhoneRecordingState.PAUSED,
            token = SESSION_A,
            distanceMeters = 3_218.0,
            elapsedSeconds = 980.0,
            trailName = "Updated Ridge"
        )
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        assertThat(harness.outgoingCommands()).isEmpty()

        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()
        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    @Test
    fun directReplacementDismissesStopConfirmationAndRequiresFreshConfirmationForB() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()

        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()

        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(sent.recordingToken).isEqualTo(SESSION_B)
    }

    @Test
    fun idleLossAndExpiryDismissStopConfirmationAndNeverReopen() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        // A -> idle -> B
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        harness.deliver(WatchPhoneRecordingState.IDLE, token = null)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()

        // Loss -> same recording returns
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        harness.repository.phoneReachabilityChanged(isReachable = false)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()

        // Expiry -> replacement arrives
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        harness.advanceTime(HeldPhoneRecording.EXPIRY_MILLIS + 1)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()
    }

    @Test
    fun recreationPreservesStopConfirmationOnlyForTheSameRecording() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        // Recreated while A is still displayed: stays open and sends one Stop for A.
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        harness.recreate(composeRule)
        composeRule.onNodeWithText("Stop and save this hike?").assertIsDisplayed()
        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()
        val first = harness.outgoingCommands().single()
        assertThat(first.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(first.recordingToken).isEqualTo(SESSION_A)
        harness.answerLastCommand(WatchPhoneRecordingState.RECORDING, SESSION_A)

        // Recreated after B replaced A: never reopens for B; B requires fresh confirmation.
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        harness.recreate(composeRule) { harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B) }
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).hasSize(1)
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()
        val second = harness.outgoingCommands().last()
        assertThat(harness.outgoingCommands()).hasSize(2)
        assertThat(second.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(second.recordingToken).isEqualTo(SESSION_B)
        harness.answerLastCommand(WatchPhoneRecordingState.RECORDING, SESSION_B)

        // Recreated after idle, then B arrives again: never reopens.
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        harness.recreate(composeRule) { harness.deliver(WatchPhoneRecordingState.IDLE, token = null) }
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_B)
        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).hasSize(2)
    }

    @Test
    fun recreationAfterAnUnseenLossOfTheSameRecordingDropsTheQuestion() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        harness.mount(composeRule)

        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        harness.recreate(composeRule) {
            harness.repository.phoneReachabilityChanged(isReachable = false)
            harness.advanceTime(1_000L)
            harness.deliver(WatchPhoneRecordingState.RECORDING, SESSION_A)
        }

        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).performClick()
        composeRule.onNodeWithTag(WatchTestTags.STOP_CONFIRM).performClick()
        val sent = harness.outgoingCommands().single()
        assertThat(sent.action).isEqualTo(WatchRecordingAction.STOP)
        assertThat(sent.recordingToken).isEqualTo(SESSION_A)
    }

    @Test
    fun aReadingThatNamesNoRecordingOffersNoButtonsAndSendsNothing() {
        val harness = PhoneRecordingWireHarness()
        harness.deliver(WatchPhoneRecordingState.RECORDING, token = null)
        harness.mount(composeRule)

        composeRule.onNodeWithTag(WatchTestTags.PRIMARY_BUTTON).assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag(WatchTestTags.STOP_BUTTON).assertIsNotEnabled().performClick()

        composeRule.onNodeWithText("Stop and save this hike?").assertDoesNotExist()
        assertThat(harness.outgoingCommands()).isEmpty()
    }

    @Test
    fun aWaitingPressDisablesEveryButton() {
        val state = held(WatchPhoneRecordingState.RECORDING)
        val (wait, _) = checkNotNull(state.wait.press(WatchRecordingAction.PAUSE, id = "p", recordingToken = SESSION_A))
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
     * The note is in view and read out by TalkBack even when the hiker had scrolled down to the
     * button: a lazy list has no node for what is scrolled away. The same refusal of a second press
     * is a new node, so it is read out again; a new reading under it is not.
     */
    @Test
    @Config(qualifiers = "w192dp-h192dp-round-watch")
    fun aRefusalComesIntoViewAndIsReadOutOncePerPress() {
        RuntimeEnvironment.setFontScale(LARGEST_FONT_SCALE)
        val paused = held(WatchPhoneRecordingState.PAUSED)
        show(paused)
        scrollTo(hasText("Paused. The ground you cover now isn’t part of the hike."))
        composeRule.onNodeWithText("Paused on your phone").assertIsNotDisplayed()

        screenState = paused.copy(wait = refused("a"))
        val note = composeRule.onNodeWithTag(WatchTestTags.REFUSAL)
        note.assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val firstNode = note.fetchSemanticsNode().id

        screenState = held(WatchPhoneRecordingState.RECORDING).copy(wait = refused("a"))
        assertThat(note.fetchSemanticsNode().id).isEqualTo(firstNode)

        screenState = held(WatchPhoneRecordingState.RECORDING).copy(wait = refused("b"))
        assertThat(note.fetchSemanticsNode().id).isNotEqualTo(firstNode)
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
            val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            val bounds = Rect(node.positionInRoot, node.size.toSize())
            assertWithMessage("$tag at $bounds on a $screen screen")
                .that(bounds.top >= 0f && bounds.bottom <= screen.height)
                .isTrue()
        }
        for (tag in listOf(WatchTestTags.PRIMARY_BUTTON, WatchTestTags.STOP_BUTTON)) {
            val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            val bounds = Rect(node.positionInRoot, node.size.toSize())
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

    private fun refused(commandId: String) =
        WatchCommandWait(refusal = WatchCommandRefusal.PHONE_UNREACHABLE, refusedCommandId = commandId)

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
