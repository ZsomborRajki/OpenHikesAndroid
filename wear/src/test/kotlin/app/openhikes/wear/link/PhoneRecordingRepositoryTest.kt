package app.openhikes.wear.link

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneRecordingRepositoryTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
    }

    private fun TestScope.repository(messageLink: WearableMessageLink = link): PhoneRecordingRepository {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

            override fun monotonicMillis(): Long = testScheduler.currentTime
        }
        return PhoneRecordingRepository(link = messageLink, clock = clock, scope = backgroundScope)
    }

    private fun reading(state: WatchPhoneRecordingState = WatchPhoneRecordingState.RECORDING, at: Long = 1_000L) =
        WatchPhoneRecording(state = state, elapsedSeconds = 60.0, distanceMeters = 320.0, updatedAtEpochMillis = at)

    /** Everything the screen shows from now on, each time it changes. */
    private fun TestScope.shownBy(repository: PhoneRecordingRepository): List<WatchPhoneRecordingDisplay> {
        val shown = mutableListOf<WatchPhoneRecordingDisplay>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repository.state.map { it.display }.distinctUntilChanged().toList(shown)
        }
        return shown
    }

    private fun PhoneRecordingRepository.push(recording: WatchPhoneRecording, phone: String = PHONE) = receive(
        app.openhikes.core.common.watch.WearableMessage(
            phone,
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
    fun askingAgainAfterASilenceKeepsNotRecordingOnScreen() = runTest {
        val repository = repository()
        val shown = shownBy(repository)

        // The open screen asks each minute, and a phone with nothing recording stays silent.
        repeat(20) {
            repository.requestReading()
            advanceTimeBy(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
        }

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(20)
        assertThat(shown)
            .containsExactly(WatchPhoneRecordingDisplay.Checking, WatchPhoneRecordingDisplay.NotRecording)
            .inOrder()
    }

    @Test
    fun aPhoneThatSaidNotRecordingAndThenWentSilentStaysNotRecordingOnScreen() = runTest {
        val repository = repository()
        val shown = shownBy(repository)
        repository.requestReading()
        runCurrent()
        repository.push(reading(WatchPhoneRecordingState.IDLE))

        // Well past the time its own reading is held for.
        repeat(20) {
            advanceTimeBy(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
            repository.requestReading()
        }
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)

        assertThat(shown)
            .containsExactly(WatchPhoneRecordingDisplay.Checking, WatchPhoneRecordingDisplay.NotRecording)
            .inOrder()
    }

    @Test
    fun anAnswerFromHoursAgoGivesWayToCheckingWhenThePhoneIsAskedAgain() = runTest {
        val repository = repository()
        repository.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)

        advanceTimeBy(HeldPhoneRecording.EXPIRY_MILLIS)
        repository.requestReading()
        runCurrent()

        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aPhoneOutOfReachStaysSoWhileItIsLookedForAndIsToldOnceItIsFound() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, emptyList())
        val repository = repository()
        val shown = shownBy(repository)
        repeat(20) {
            repository.requestReading()
            advanceTimeBy(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
        }
        assertThat(shown)
            .containsExactly(WatchPhoneRecordingDisplay.Checking, WatchPhoneRecordingDisplay.OutOfReach)
            .inOrder()

        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf(PHONE))
        repository.requestReading()
        runCurrent()
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)

        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun aPhoneLostWhileItIsAskedAgainIsToldAtOnceAndItsSilenceDoesNotBringItBack() = runTest {
        val repository = repository()
        repository.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        repository.requestReading()
        runCurrent()

        repository.phoneReachabilityChanged(isReachable = false)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)

        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)
    }

    @Test
    fun anAskIsOutBeforeThePhoneIsLookedUp() = runTest {
        val repository = repository()
        repository.phoneReachabilityChanged(isReachable = false)

        // Back in reach: the link has not been asked for it yet, and a Start tapped now must wait.
        repository.phoneReachabilityChanged(isReachable = true)

        assertThat(link.sent).isEmpty()
        assertThat(repository.state.value.isAwaitingAnswer).isTrue()
    }

    @Test
    fun theSilenceAfterAnEarlierAskDoesNotAnswerALaterOne() = runTest {
        val repository = repository()
        repository.requestReading()
        advanceTimeBy(3_000L)
        repository.requestReading()

        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS - 1_000L)
        assertThat(repository.state.value.isAwaitingAnswer).isTrue()

        advanceTimeBy(1_001L)
        assertThat(repository.state.value.isAwaitingAnswer).isFalse()
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
    }

    @Test
    fun anEarlierLookupThatFoundNoPhoneDoesNotEndALaterAskThatFoundOne() = runTest {
        val firstLookup = CompletableDeferred<List<String>>()
        var lookups = 0
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = { if (++lookups == 1) firstLookup.await() else listOf(PHONE) }
        )
        val repository = repository(gatedLink)
        repository.requestReading()
        runCurrent()
        repository.requestReading()
        runCurrent()

        firstLookup.complete(emptyList())
        runCurrent()

        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        assertThat(repository.state.value.isAwaitingAnswer).isTrue()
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
    fun aStopFromBeforeTheLatestRecordingCannotEndAReachabilityCheck() = runTest {
        val repository = repository()
        repository.push(reading(at = 3_000L))
        repository.phoneReachabilityChanged(isReachable = false)
        repository.phoneReachabilityChanged(isReachable = true)
        runCurrent()

        val stopped = repository.push(WatchPhoneRecording.idle(2_000L).copy(recordingEnded = true))

        assertThat(stopped).isFalse()
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
    }

    @Test
    fun stopOrderingUsesEachPhonesOwnClock() = runTest {
        val repository = repository()
        repository.push(reading(at = 3_000L))
        assertThat(repository.push(WatchPhoneRecording.idle(4_000L).copy(recordingEnded = true))).isTrue()
        repository.phoneReachabilityChanged(isReachable = false)

        val stopped = repository.push(WatchPhoneRecording.idle(2_000L).copy(recordingEnded = true), phone = "new-phone")

        assertThat(stopped).isTrue()
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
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

    @Test
    fun stalledDiscoveryTimesOutFromTheTapAndReenablesControls() = runTest {
        val discovery = CompletableDeferred<List<String>>()
        val gatedLink = GatedWearableMessageLink(link, onNearbyPeers = { discovery.await() })
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        runCurrent()

        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS - 1)
        runCurrent()
        assertThat(repository.state.value.wait.pendingAction).isEqualTo(WatchRecordingAction.STOP)
        assertThat(repository.state.value.wait.refusal).isNull()
        assertThat((repository.state.value.display as WatchPhoneRecordingDisplay.Active).acceptsPresses).isFalse()

        advanceTimeBy(1)
        runCurrent()
        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat((repository.state.value.display as WatchPhoneRecordingDisplay.Active).acceptsPresses).isTrue()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).isEmpty()

        discovery.complete(listOf(PHONE))
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).isEmpty()
    }

    @Test
    fun aReplyAtTheDeadlineCannotWinBeforeTheTimeoutRuns() = runTest {
        val repository = repository()
        repository.push(reading().copy(recordingToken = "s-1"))
        repository.press(WatchRecordingAction.PAUSE, "s-1")
        runCurrent()

        val sent = link.sentTo(WatchLinkPaths.COMMAND).single()
        val command = checkNotNull(WatchLinkCodec.decodeCommand(sent.payload))
        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS)
        assertThat(repository.state.value.wait.pending?.id).isEqualTo(command.id)

        repository.answer(WatchCommandOutcome(command.id, reading(WatchPhoneRecordingState.PAUSED, at = 2_000L)))

        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
    }

    @Test
    fun stalledSendTimesOutFromTheTapAndReenablesControlsWithoutRetrying() = runTest {
        val sendGate = CompletableDeferred<Boolean>()
        val gatedLink = GatedWearableMessageLink(
            link,
            onSend = { nodeId, path, payload ->
                link.send(nodeId, path, payload)
                sendGate.await()
            }
        )
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).hasSize(1)

        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS - 1)
        runCurrent()
        assertThat(repository.state.value.wait.pendingAction).isEqualTo(WatchRecordingAction.STOP)
        assertThat(repository.state.value.wait.refusal).isNull()

        advanceTimeBy(1)
        runCurrent()
        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat((repository.state.value.display as WatchPhoneRecordingDisplay.Active).acceptsPresses).isTrue()

        sendGate.complete(true)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).hasSize(1)
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
    }

    @Test
    fun losingThePhoneBeforeDiscoveryReleasesDropsTheUnsentCommand() = runTest {
        val discovery = CompletableDeferred<List<String>>()
        val gatedLink = GatedWearableMessageLink(link, onNearbyPeers = { discovery.await() })
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        runCurrent()
        assertThat(repository.state.value.wait.pendingAction).isEqualTo(WatchRecordingAction.STOP)

        repository.phoneReachabilityChanged(isReachable = false)
        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.OutOfReach)

        discovery.complete(listOf(PHONE))
        runCurrent()

        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).isEmpty()
    }

    @Test
    fun aSubsequentPressIsNotClearedOrOverwrittenWhenAnEarlierStalledDiscoveryCompletes() = runTest {
        val firstDiscovery = CompletableDeferred<List<String>>()
        var discoveryCalls = 0
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = {
                discoveryCalls++
                if (discoveryCalls == 1) {
                    withContext(NonCancellable) { firstDiscovery.await() }
                } else {
                    listOf(PHONE)
                }
            }
        )
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        runCurrent()
        repository.phoneReachabilityChanged(isReachable = false)

        repository.push(reading().copy(recordingToken = "s-1"))
        repository.press(WatchRecordingAction.PAUSE, "s-1")
        runCurrent()

        firstDiscovery.complete(listOf(PHONE))
        runCurrent()

        val sentCommand = checkNotNull(
            WatchLinkCodec.decodeCommand(link.sentTo(WatchLinkPaths.COMMAND).single().payload)
        )
        assertThat(sentCommand.action).isEqualTo(WatchRecordingAction.PAUSE)
        assertThat(repository.state.value.wait.pending?.id).isEqualTo(sentCommand.id)
        assertThat(repository.state.value.wait.refusal).isNull()

        repository.answer(WatchCommandOutcome(sentCommand.id, reading(WatchPhoneRecordingState.PAUSED, at = 2_000L)))
        runCurrent()

        val display = repository.state.value.display as WatchPhoneRecordingDisplay.Active
        assertThat(display.isPaused).isTrue()
        assertThat(display.acceptsPresses).isTrue()
        assertThat(repository.state.value.wait.refusal).isNull()
    }

    @Test
    fun aTimelyAnswerAfterSlowDiscoveryAndSendCompletesWithinTheSingleBudget() = runTest {
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = {
                delay(3_000L)
                listOf(PHONE)
            },
            onSend = { nodeId, path, payload ->
                delay(3_000L)
                link.send(nodeId, path, payload)
            }
        )
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.PAUSE, "s-1")
        advanceTimeBy(6_000L)
        runCurrent()

        val sentCommand = checkNotNull(
            WatchLinkCodec.decodeCommand(link.sentTo(WatchLinkPaths.COMMAND).single().payload)
        )
        assertThat(repository.state.value.wait.pending?.id).isEqualTo(sentCommand.id)

        advanceTimeBy(2_000L)
        repository.answer(WatchCommandOutcome(sentCommand.id, reading(WatchPhoneRecordingState.PAUSED, at = 9_000L)))
        runCurrent()

        val display = repository.state.value.display as WatchPhoneRecordingDisplay.Active
        assertThat(display.isPaused).isTrue()
        assertThat(display.acceptsPresses).isTrue()
        assertThat(repository.state.value.wait.refusal).isNull()

        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS)
        runCurrent()
        assertThat(repository.state.value.wait.refusal).isNull()
    }

    @Test
    fun discoverySendAndReplyShareOneTimeoutBudgetFromTheTap() = runTest {
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = {
                delay(4_000L)
                listOf(PHONE)
            },
            onSend = { nodeId, path, payload ->
                delay(4_000L)
                link.send(nodeId, path, payload)
            }
        )
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.PAUSE, "s-1")
        advanceTimeBy(8_000L)
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).hasSize(1)
        assertThat(repository.state.value.wait.pendingAction).isEqualTo(WatchRecordingAction.PAUSE)

        advanceTimeBy(2_000L)
        runCurrent()
        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
    }

    @Test
    fun aDiscoveryThatIgnoresCancellationStillEndsTheWaitAtTheDeadlineAndNeverSends() = runTest {
        val discovery = CompletableDeferred<List<String>>()
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = { withContext(NonCancellable) { discovery.await() } }
        )
        val repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        advanceTimeBy(PhoneRecordingRepository.COMMAND_TIMEOUT_MILLIS)
        runCurrent()

        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(repository.state.value.wait.refusal).isEqualTo(WatchCommandRefusal.PHONE_UNREACHABLE)
        assertThat((repository.state.value.display as WatchPhoneRecordingDisplay.Active).acceptsPresses).isTrue()

        discovery.complete(listOf(PHONE))
        runCurrent()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).isEmpty()
    }

    @Test
    fun losingThePhoneAsDiscoveryReturnsDropsTheUnsentCommand() = runTest {
        lateinit var repository: PhoneRecordingRepository
        val gatedLink = GatedWearableMessageLink(
            link,
            onNearbyPeers = {
                repository.phoneReachabilityChanged(isReachable = false)
                listOf(PHONE)
            }
        )
        repository = repository(gatedLink)
        repository.push(reading().copy(recordingToken = "s-1"))

        repository.press(WatchRecordingAction.STOP, "s-1")
        runCurrent()

        assertThat(repository.state.value.wait.pending).isNull()
        assertThat(link.sentTo(WatchLinkPaths.COMMAND)).isEmpty()
    }

    private class GatedWearableMessageLink(
        private val delegate: FakeWearableMessageLink,
        private val onNearbyPeers: suspend (String) -> List<String> = { delegate.nearbyPeers(it) },
        private val onSend: suspend (String, String, ByteArray) -> Boolean = { nodeId, path, payload ->
            delegate.send(nodeId, path, payload)
        }
    ) : WearableMessageLink {
        override val messages: Flow<WearableMessage> = delegate.messages

        override suspend fun nearbyPeers(capability: String): List<String> = onNearbyPeers(capability)

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean =
            onSend(nodeId, path, payload)
    }

    private companion object {
        const val PHONE = "phone-node"
    }
}
