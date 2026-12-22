package app.openhikes.core.location

import android.content.Intent
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikeReminderAction
import app.openhikes.core.model.HikeReminderKind
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.TrailWalkPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HikeReminderActionHandlerTest {
    @Test
    fun performsMatchingActionsAndRejectsMismatchedOrButtonlessKinds() = runTest {
        val recording = LocalFakeRecordingController()
        recording.start()
        val walk = StubTrailWalkController()
        val handler = HikeReminderActionHandler(recording, walk)

        assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.PAUSE_RECORDING)).isTrue()
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)

        assertThat(handler.perform(HikeReminderAction.RESUME, HikeReminderKind.RESUME_RECORDING)).isTrue()
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)

        assertThat(handler.perform(HikeReminderAction.RESUME, HikeReminderKind.RESUME_WALK)).isTrue()
        assertThat(walk.resumeCalls).isEqualTo(1)

        // Mismatched action/kind pairs and buttonless kinds do nothing.
        assertThat(handler.perform(HikeReminderAction.RESUME, HikeReminderKind.PAUSE_RECORDING)).isFalse()
        assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.RESUME_RECORDING)).isFalse()
        assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.LEFT_THE_TRAIL)).isFalse()
        assertThat(handler.perform(HikeReminderAction.RESUME, HikeReminderKind.AFTER_DARK)).isFalse()
        assertThat(handler.perform(HikeReminderAction.PAUSE, HikeReminderKind.LONG_AUTO_PAUSE)).isFalse()
        assertThat(walk.resumeCalls).isEqualTo(1)
    }

    @Test
    fun aResumeAndroidRefusedIsAnsweredAsNotDone() = runTest {
        val recording = LocalFakeRecordingController()
        recording.start()
        recording.pause()
        recording.refusesResume = true
        val handler = HikeReminderActionHandler(recording, StubTrailWalkController())

        assertThat(handler.perform(HikeReminderAction.RESUME, HikeReminderKind.RESUME_RECORDING)).isFalse()
        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.PAUSED)
    }

    @Test
    fun receiverDispatchesBroadcastIntentToActionHandler() = runTest {
        val recording = LocalFakeRecordingController()
        recording.start()
        recording.pause()
        val walk = StubTrailWalkController()
        val receiver = HikeReminderActionReceiver().apply {
            actionHandler = HikeReminderActionHandler(recording, walk)
            applicationScope = kotlinx.coroutines.CoroutineScope(
                backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)
            )
        }
        val intent = Intent(HikeReminderActionReceiver.ACTION_REMINDER_BUTTON)
            .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_KIND, HikeReminderKind.RESUME_RECORDING.storageKey)
            .putExtra(HikeReminderActionReceiver.EXTRA_REMINDER_ACTION, HikeReminderAction.RESUME.wireValue)

        receiver.dispatchIntentForTest(intent)

        assertThat(recording.state.value.phase).isEqualTo(RecordingPhase.RECORDING)
    }

    private class StubTrailWalkController : TrailWalkController {
        private val session = MutableStateFlow(
            TrailWalkSessionState(walkedHikeId = HikeId("walk-1"), phase = TrailWalkPhase.PAUSED)
        )
        private val progress = MutableStateFlow(TrailWalkProgressState())
        var resumeCalls: Int = 0

        override val sessionState: StateFlow<TrailWalkSessionState> = session
        override val progressState: StateFlow<TrailWalkProgressState> = progress
        override fun activeSeconds(): Double = 0.0
        override suspend fun restoreAtLaunch() = Unit
        override fun attachForegroundHike(
            hike: app.openhikes.core.model.Hike,
            profile: app.openhikes.core.model.RouteProfile
        ) = Unit
        override fun detachForegroundHike(hikeId: HikeId) = Unit
        override suspend fun startByHand(hikeId: HikeId): Boolean = false
        override suspend fun pause(): Boolean = false
        override suspend fun pause(expectedWalk: app.openhikes.core.model.AskedWalkKey): TrailWalkPhaseChange =
            TrailWalkPhaseChange.STALE
        override suspend fun resume(): Boolean {
            resumeCalls += 1
            session.value = session.value.copy(phase = TrailWalkPhase.FOLLOWING)
            return true
        }
        override suspend fun resume(expectedWalk: app.openhikes.core.model.AskedWalkKey): TrailWalkPhaseChange =
            if (session.value.activeWalkKey == expectedWalk && resume()) {
                TrailWalkPhaseChange.CHANGED
            } else {
                TrailWalkPhaseChange.STALE
            }
        override suspend fun endWalk(expectedWalk: app.openhikes.core.model.AskedWalkKey?): TrailWalkEnd =
            if (expectedWalk != null && session.value.activeWalkKey != expectedWalk) {
                TrailWalkEnd.Stale
            } else {
                TrailWalkEnd.Discarded
            }
        override suspend fun setAutoFollowEnabled(hikeId: HikeId, enabled: Boolean): Boolean = true
        override fun onHikeDeleted(hikeId: HikeId) = Unit
        override fun onHikeRouteChanged(hikeId: HikeId, newRoute: List<app.openhikes.core.model.RouteCoordinate>) = Unit
        override fun dismissStartNotice() = Unit
        override fun keepFollowingAfterOffTrail(expectedWalk: app.openhikes.core.model.AskedWalkKey?) = Unit
        override fun consumeLastEndedWalk() = Unit
        override fun onLocationPermissionDenied(hasCoarse: Boolean) = Unit
        override fun dismissPermissionIssue() = Unit
        override suspend fun setJunctionWarningsEnabled(enabled: Boolean) = true
        override fun onAppForegrounded() = Unit
    }
}
