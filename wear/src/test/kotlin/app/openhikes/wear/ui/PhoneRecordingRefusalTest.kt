package app.openhikes.wear.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The phone refuses a button pressed on a small round watch at the largest font, with the list
 * scrolled down to where the note is not: a list has no node for what is scrolled away, so the note
 * is brought into view, where TalkBack reads it out, once for each refused press.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneRecordingRefusalTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val service = shadowOf(
        ApplicationProvider.getApplicationContext<Application>().getSystemService(AccessibilityManager::class.java)
    )
    private val note get() = composeRule.onNodeWithTag(WatchTestTags.REFUSAL)
    private val list get() = composeRule.onNode(hasScrollToNodeAction())
    private var state by mutableStateOf(held(WatchPhoneRecordingState.PAUSED))
    private var eventsRead = 0

    @Before
    fun showScrolledDown() {
        service.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
        service.setEnabled(true)
        RuntimeEnvironment.setFontScale(LARGEST_FONT_SCALE)
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    PhoneRecordingScreen(
                        state = state,
                        distanceUnit = DistanceUnit.IMPERIAL,
                        onPress = { _, _ -> },
                        onAcknowledgeRefusal = {},
                        nowMonotonicMillis = { 0L }
                    )
                }
            }
        }
        list.performScrollToNode(hasText("Paused. The ground you cover now isn’t part of the hike."))
        composeRule.onNodeWithText("Paused on your phone").assertIsNotDisplayed()
    }

    @Test
    fun theNoteComesIntoViewAndIsReadOutOncePerRefusedPress() {
        state = state.copy(wait = refused("a"))
        composeRule.waitForIdle()
        note.assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertThat(isNoteReadOut()).isTrue()
        val noteId = note.fetchSemanticsNode().id
        val dismissId = dismissId()

        state = held(WatchPhoneRecordingState.RECORDING).copy(wait = refused("a"))
        assertThat(isNoteReadOut()).isFalse()

        state = state.copy(wait = refused("b"))
        assertThat(isNoteReadOut()).isTrue()
        // The same nodes, so TalkBack's focus stays where it was.
        assertThat(note.fetchSemanticsNode().id).isEqualTo(noteId)
        assertThat(dismissId()).isEqualTo(dismissId)
    }

    @Test
    fun aFingerOnTheListOnlyPutsTheNoteOffUntilItLetsGo() {
        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, -viewConfiguration.touchSlop * 2))
        }
        state = state.copy(wait = refused("a"))
        composeRule.waitForIdle()
        assertThat(isNoteBelowTheTop()).isFalse()

        list.performTouchInput { up() }

        composeRule.waitForIdle()
        assertThat(isNoteBelowTheTop()).isTrue()
    }

    private fun isNoteBelowTheTop(): Boolean = note.isDisplayed() && note.getUnclippedBoundsInRoot().top > 0.dp

    /** Whether Compose reported the note, a live region, to the accessibility service since the last call. */
    private fun isNoteReadOut(): Boolean {
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(EVENT_BATCH_MILLIS)
        composeRule.waitForIdle()
        val noteId = note.fetchSemanticsNode().id
        val events = service.sentAccessibilityEvents.drop(eventsRead)
        eventsRead += events.size
        return events.any {
            it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && shadowOf(it).virtualDescendantId == noteId
        }
    }

    private fun dismissId(): Int = composeRule.onNodeWithText("Dismiss").fetchSemanticsNode().id

    private fun refused(commandId: String) =
        WatchCommandWait(refusal = WatchCommandRefusal.PHONE_UNREACHABLE, refusedCommandId = commandId)

    private fun held(recordingState: WatchPhoneRecordingState) = WatchPhoneLinkState().received(
        WatchPhoneRecording(
            state = recordingState,
            elapsedSeconds = 754.0,
            distanceMeters = 2_414.0,
            distanceUnit = DistanceUnit.IMPERIAL,
            trailName = "Thumsee Loop",
            isAutoPaused = false,
            updatedAtEpochMillis = 1L,
            recordingToken = "session-a"
        ),
        atMonotonicMillis = 0L
    )

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** Longer than the pause Compose leaves between two batches of events. */
        const val EVENT_BATCH_MILLIS = 300L
    }
}
