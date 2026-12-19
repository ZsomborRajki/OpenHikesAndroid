package app.openhikes.wear.link

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingAction
import app.openhikes.core.testing.FakeWearableMessageLink
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneRecordingRepositoryTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }

    private fun TestScope.repository(): PhoneRecordingRepository {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

            override fun monotonicMillis(): Long = testScheduler.currentTime
        }
        return PhoneRecordingRepository(link = link, clock = clock, scope = backgroundScope)
    }

    private fun reading(state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING, at: Long = 1_000L) =
        WatchPhoneRecording(state = state, elapsedSeconds = 60.0, distanceMeters = 320.0, updatedAtEpochMillis = at)

    private fun PhoneRecordingRepository.push(recording: WatchPhoneRecording) = receive(
        app.openhikes.core.common.watch.WearableMessage(
            PHONE,
            WatchLinkPaths.RECORDING,
            WatchLinkCodec.encodeRecording(recording)
        )
    )

    private fun PhoneRecordingRepository.answer(outcome: WatchCommandOutcome) = receive(
        app.openhikes.core.common.watch.WearableMessage(
            PHONE,
            WatchLinkPaths.COMMAND_OUTCOME,
            WatchLinkCodec.encodeOutcome(outcome)
        )
    )

    @Test
    fun withNoPhoneNearbyTheWatchSaysSo() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, emptyList())
        val repository = repository()

        repository.requestReading()
        runCurrent()

        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)
        assertThat(link.sent).isEmpty()
    }

    @Test
    fun askingThePhoneChecksUntilItAnswersOrStaysSilent() = runTest {
        val repository = repository()

        repository.requestReading()
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST).single().nodeId).isEqualTo(PHONE)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)

        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aPushShowsThePhonesHikeUntilThePhoneStopsRenewingIt() = runTest {
        val repository = repository()
        repository.requestReading()
        runCurrent()

        repository.push(reading())
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)

        assertThat(repository.state.value.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)

        advanceTimeBy(HeldPhoneRecording.EXPIRY_MILLIS)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aPressIsSentOnceAndItsAnswerUpdatesTheScreen() = runTest {
        val repository = repository()
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.PAUSE, "s-1")
        assertThat(repository.press(WatchRecordingAction.STOP, "s-1")).isNull()
        runCurrent()

        val command = checkNotNull(WatchLinkCodec.decodeCommand(link.sentTo(WatchLinkPaths.COMMAND).single().payload))
        assertThat(command.action).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(command.recordingToken).isEqualTo("s-1")
        assertThat(repository.state.value.wait.pendingAction).isEqualTo(WatchRecordingAction.PAUSE)

        repository.answer(WatchCommandOutcome(command.id, reading(WatchPhoneRecordingState.PAUSED, at = 2_000L)))
        runCurrent()

        val display = repository.state.value.display as WatchPhoneRecordingDisplay.Active
        assertThat(display.isPaused).isTrue()
        assertThat(display.acceptsPresses).isTrue()
        assertThat(repository.state.value.wait.refusal).isNull()
    }

    @Test
    fun aPressSendsItsExplicitTokenEvenAfterANewerRecordingArrives() = runTest {
        val repository = repository()
        repository.push(reading(at = 1_000L).copy(recordingToken = "s-a"))
        repository.push(reading(at = 2_000L).copy(recordingToken = "s-b"))

        repository.press(WatchRecordingAction.PAUSE, "s-a")
        runCurrent()

        val command = checkNotNull(WatchLinkCodec.decodeCommand(link.sentTo(WatchLinkPaths.COMMAND).single().payload))
        assertThat(command.action).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(command.recordingToken).isEqualTo("s-a")
    }

    @Test
    fun anUnansweredPressEndsAsUnreachableAndKeepsTheRunningHike() = runTest {
        val repository = repository()
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS + 1)

        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat(repository.state.value.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).hasSize(1)

        repository.acknowledgeRefusal()
        assertThat(repository.state.value.wait.refusal).isNull()
    }

    @Test
    fun aPressTheLinkCannotTakeEndsAtOnce() = runTest {
        link.deliversSends = false
        val repository = repository()
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.PAUSE, "s-1")
        runCurrent()

        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
    }

    @Test
    fun losingThePhoneDropsItsHikeAndFindingItAsksAgain() = runTest {
        val repository = repository()
        repository.push(reading())

        repository.phoneReachabilityChanged(isReachable = false)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)

        repository.phoneReachabilityChanged(isReachable = true)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
    }

    @Test
    fun aTileGlanceAsksAtMostOncePerLeaseRenewal() = runTest {
        val repository = repository()

        repository.requestReadingIfQuiet()
        runCurrent()
        repository.requestReadingIfQuiet()
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(1)

        advanceTimeBy(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
        repository.requestReadingIfQuiet()
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(2)
    }

    @Test
    fun anAnswerForAPressNobodyWaitsOnIsIgnored() = runTest {
        val repository = repository()
        repository.push(reading(at = 5_000L))

        repository.answer(
            WatchCommandOutcome(
                "stale",
                reading(WatchPhoneRecordingState.IDLE, at = 1_000L),
                WatchCommandRefusal.BUSY_FINISHING
            )
        )

        assertThat(repository.state.value.wait.refusal).isNull()
        assertThat(repository.state.value.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)
    }

    private companion object {
        const val PHONE = "phone-node"
    }
}
