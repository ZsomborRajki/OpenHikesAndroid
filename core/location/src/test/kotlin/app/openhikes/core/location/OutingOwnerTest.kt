package app.openhikes.core.location

import app.openhikes.core.model.RecordingEnergyProfile
import app.openhikes.core.model.RecordingPhase
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
import org.junit.Test

class OutingOwnerTest {
    private val service = LocalFakeServiceBridge()
    private val owner = OutingOwner(service)

    @Test
    fun aWalkMayBeginOnlyWithNoRecordingThereOrAskedFor() {
        val recording = MutableStateFlow(RecordingSessionState())
        var isStartPending = false
        owner.recorderIs(recording) { isStartPending }
        assertThat(owner.mayWalk()).isTrue()

        isStartPending = true
        assertThat(owner.mayWalk()).isFalse()

        isStartPending = false
        recording.value = session(RecordingPhase.WAITING_FOR_FIX)
        assertThat(owner.mayWalk()).isFalse()

        recording.value = RecordingSessionState()
        assertThat(owner.mayWalk()).isTrue()
    }

    @Test
    fun aRecordingIsThereFromWhenItFirstRunsUntilItIsOver() {
        val claims = listOf(
            RecordingSessionState() to RecordingClaim.NONE,
            // A start that failed before there was a session is over.
            RecordingSessionState(phase = RecordingPhase.FAILED) to RecordingClaim.NONE,
            RecordingSessionState(phase = RecordingPhase.RECOVERING) to RecordingClaim.UNSETTLED,
            session(RecordingPhase.RECOVERING) to RecordingClaim.UNSETTLED,
            session(RecordingPhase.WAITING_FOR_FIX) to RecordingClaim.UNSETTLED,
            session(RecordingPhase.FAILED) to RecordingClaim.DRAFT,
            // As its failure leaves one that never ran, once the hiker has dismissed it.
            session(RecordingPhase.PAUSED) to RecordingClaim.DRAFT,
            session(RecordingPhase.WAITING_FOR_FIX).copy(hasRun = true) to RecordingClaim.THERE,
            session(RecordingPhase.RECORDING).copy(hasRun = true) to RecordingClaim.THERE,
            session(RecordingPhase.PAUSED).copy(hasRun = true) to RecordingClaim.THERE,
            session(RecordingPhase.SAVING).copy(hasRun = true) to RecordingClaim.THERE,
            session(RecordingPhase.FAILED).copy(hasRun = true) to RecordingClaim.THERE
        )
        for ((state, claim) in claims) {
            owner.recorderIs(MutableStateFlow(state)) { false }
            assertWithMessage("$state").that(owner.claim).isEqualTo(claim)
            assertWithMessage("$state").that(owner.mayWalk()).isEqualTo(claim == RecordingClaim.NONE)
        }
    }

    @Test
    fun theServiceRunsUntilNeitherHasIt() = runTest {
        owner.walkService.ensureStarted()
        owner.recordingService.ensureStarted()

        owner.walkService.stopService()
        assertThat(service.isRunning).isTrue()

        owner.recordingService.stopService()
        assertThat(service.isRunning).isFalse()
    }

    @Test
    fun eachGivesBackOnlyWhatItTook() = runTest {
        owner.recordingService.stopService()
        owner.walkService.stopService()
        // Such as a service that Android has just started again for a walk still to be brought back.
        assertThat(service.stopServiceCount).isEqualTo(0)

        owner.walkService.ensureStarted()
        owner.recordingService.stopService()
        assertThat(service.isRunning).isTrue()
    }

    @Test
    fun aRefusedStartHoldsNothing() = runTest {
        owner.walkService.ensureStarted()
        service.nextEnsureStartedError = SecurityException("Refused")
        refused { owner.recordingService.ensureStarted() }
        assertThat(service.isRunning).isTrue()

        owner.walkService.stopService()
        assertThat(service.isRunning).isFalse()
    }

    @Test
    fun aRefusedStartKeepsTheServiceItsOutingHadBefore() = runTest {
        owner.recordingService.ensureStarted()
        service.nextEnsureStartedError = IllegalStateException("Refused")
        refused { owner.recordingService.ensureStarted() }
        assertThat(service.isRunning).isTrue()

        owner.recordingService.stopService()
        assertThat(service.isRunning).isFalse()
    }

    /** The walk left the service to a recording that then did not get it: nobody is left to stop it. */
    @Test
    fun aServiceLeftToAStartThatIsRefusedIsStopped() = runTest {
        owner.walkService.ensureStarted()
        service.nextEnsureStartedError = SecurityException("Refused")
        service.onEnsureStarted = { owner.walkService.stopService() }

        refused { owner.recordingService.ensureStarted() }

        assertThat(service.isRunning).isFalse()
    }

    /** The two threads the engines run on, met at the one moment that would leave a recording without a service. */
    @Test
    fun aStopUnderWayIsOverBeforeTheOtherAsksForTheService() {
        val calls = CopyOnWriteArrayList<String>()
        lateinit var recorder: Thread
        val bridge = object : RecordingServiceBridge {
            override suspend fun ensureStarted() {
                calls += "start"
            }

            override fun stopService() {
                recorder = thread { runBlocking { raced.recordingService.ensureStarted() } }
                while (recorder.state != Thread.State.BLOCKED && recorder.isAlive) Thread.onSpinWait()
                calls += "stop"
            }

            lateinit var raced: OutingOwner
        }
        val raced = OutingOwner(bridge).also { bridge.raced = it }
        runBlocking { raced.walkService.ensureStarted() }

        raced.walkService.stopService()
        recorder.join()

        assertThat(calls).containsExactly("start", "stop", "start").inOrder()
    }

    @Test
    fun aWalkNeitherChangesNorStopsTheFixesARecordingAskedFor() {
        val feed = LocalFakeLocationFeed()
        val walkAsks = { owner.takeWalkLocation { feed.startUpdates(RecordingEnergyProfile.Precise) } }
        assertThat(walkAsks()).isEqualTo(LocationRegistrationResult.Registered)
        owner.takeRecordingLocation { feed.updateProfile(RecordingEnergyProfile.PausedWatch) }

        owner.giveWalkLocationBack { feed.stopUpdates() }
        assertThat(walkAsks()).isNull()
        assertThat(feed.activeProfile.value).isEqualTo(RecordingEnergyProfile.PausedWatch)

        owner.giveRecordingLocationBack { feed.stopUpdates() }
        assertThat(feed.activeProfile.value).isNull()
        assertThat(walkAsks()).isEqualTo(LocationRegistrationResult.Registered)
    }

    @Test
    fun aRecordingGivesBackOnlyFixesItAskedFor() {
        val feed = LocalFakeLocationFeed()
        owner.takeWalkLocation { isOwn ->
            assertThat(isOwn).isFalse()
            feed.startUpdates(RecordingEnergyProfile.Precise)
        }

        owner.giveRecordingLocationBack { feed.stopUpdates() }

        assertThat(feed.activeProfile.value).isEqualTo(RecordingEnergyProfile.Precise)
        owner.takeWalkLocation { isOwn ->
            assertThat(isOwn).isTrue()
            LocationRegistrationResult.Registered
        }
    }

    private fun refused(start: suspend () -> Unit) {
        assertThrows(RuntimeException::class.java) { runBlocking { start() } }
    }

    private fun session(phase: RecordingPhase) = RecordingSessionState(phase = phase, sessionId = "session")
}
