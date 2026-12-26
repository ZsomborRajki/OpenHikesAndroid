package app.openhikes.shell

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkSessionState
import app.openhikes.core.location.activityHaptics
import app.openhikes.core.model.ActivityHaptic
import app.openhikes.core.model.ActivityHapticCue
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.testing.android.RecordingHapticFeedback
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.haptics.InteractionHaptics
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShellHapticsEffectTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val recording = MutableStateFlow(
        RecordingSessionState(phase = RecordingPhase.PAUSED, sessionId = "session")
    )
    private val walk = MutableStateFlow(TrailWalkSessionState())
    private val haptics = activityHaptics(recording, walk)
    private val interactions = InteractionHaptics()
    private val played = RecordingHapticFeedback()
    private val owner = TestLifecycleOwner()
    private var isShown by mutableStateOf(true)

    @Test
    fun eachChangeIsPlayedOnceAndRotationOrReturningToTheAppReplaysNothing() {
        setContent()
        // Reconnecting to a paused recording plays nothing.
        assertThat(played.types).isEmpty()

        setPhase(RecordingPhase.RECORDING)
        assertThat(played.types).containsExactly(HapticFeedbackType.ToggleOn)

        // A fresh composition, as after a rotation, takes what is true now as its baseline.
        composeRule.runOnIdle { isShown = false }
        composeRule.runOnIdle { isShown = true }
        composeRule.waitForIdle()
        assertThat(played.types).hasSize(1)

        // Paused from the Quick Settings tile while the app is in the background: not played then,
        // and not replayed on return.
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        setPhase(RecordingPhase.PAUSED)
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
        assertThat(played.types).hasSize(1)

        // Back on screen, a change from anywhere (here auto-resume) is played once.
        setPhase(RecordingPhase.RECORDING)
        assertThat(played.types).containsExactly(HapticFeedbackType.ToggleOn, HapticFeedbackType.ToggleOn).inOrder()
    }

    @Test
    fun identicalHitsAreDistinctButReturningNeverReplaysTheLastHitOrABackgroundFailure() {
        setContent()
        repeat(2) {
            composeRule.runOnIdle { interactions.signal(InteractionHaptic.TARGET_HIT) }
        }
        composeRule.runOnIdle { isShown = false }
        composeRule.runOnIdle { isShown = true }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.runOnIdle { interactions.signal(InteractionHaptic.FAILED) }
        composeRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.runOnIdle { interactions.signal(InteractionHaptic.PIN_DROPPED) }
        composeRule.waitForIdle()
        assertThat(played.types).containsExactly(
            HapticFeedbackType.ContextClick,
            HapticFeedbackType.ContextClick,
            HapticFeedbackType.LongPress
        ).inOrder()
    }

    @Test
    fun aRecordingSavedOrRejectedAndAWalkRefusedSoundTheirOwnWord() {
        recording.value = RecordingSessionState(phase = RecordingPhase.RECORDING, sessionId = "session")
        walk.value = TrailWalkSessionState(
            walkedHikeId = HikeId("thumsee"),
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = 1L,
            hapticCue = ActivityHapticCue(serial = 3L, haptic = ActivityHaptic.BEGAN)
        )
        setContent()

        setPhase(RecordingPhase.SAVING)
        assertThat(played.types).isEmpty()
        setPhase(RecordingPhase.FAILED)
        setPhase(RecordingPhase.SAVING)
        setPhase(RecordingPhase.IDLE)
        walk.update { it.copy(hapticCue = ActivityHapticCue(serial = 4L, haptic = ActivityHaptic.FAILED)) }
        composeRule.waitForIdle()

        assertThat(played.types).containsExactly(
            HapticFeedbackType.Reject,
            HapticFeedbackType.Confirm,
            HapticFeedbackType.Reject
        ).inOrder()
    }

    @Test
    fun eachMomentUsesThePlatformsWordForIt() {
        assertThat(ActivityHaptic.BEGAN.feedbackType).isEqualTo(HapticFeedbackType.ToggleOn)
        assertThat(ActivityHaptic.RESUMED.feedbackType).isEqualTo(HapticFeedbackType.ToggleOn)
        assertThat(ActivityHaptic.PAUSED.feedbackType).isEqualTo(HapticFeedbackType.ToggleOff)
        assertThat(ActivityHaptic.DISCARDED.feedbackType).isEqualTo(HapticFeedbackType.ToggleOff)
        assertThat(ActivityHaptic.TRACKING_BEGAN.feedbackType).isEqualTo(HapticFeedbackType.SegmentTick)
        assertThat(ActivityHaptic.SAVED.feedbackType).isEqualTo(HapticFeedbackType.Confirm)
        assertThat(ActivityHaptic.FAILED.feedbackType).isEqualTo(HapticFeedbackType.Reject)
    }

    private fun setContent() {
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides played, LocalLifecycleOwner provides owner) {
                if (isShown) ShellHapticsEffect(haptics, interactions.changes)
            }
        }
        composeRule.waitForIdle()
    }

    /** Moves the recording to [phase] with the cue its engine would number for that change. */
    private fun setPhase(phase: RecordingPhase) {
        composeRule.runOnIdle {
            recording.update { current ->
                val cue = ActivityHaptic.forRecording(current.phase, phase)?.let { haptic ->
                    ActivityHapticCue(serial = (current.hapticCue?.serial ?: 0L) + 1L, haptic = haptic)
                }
                current.copy(phase = phase, hapticCue = cue ?: current.hapticCue)
            }
        }
        composeRule.waitForIdle()
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle
            get() = registry
    }
}
