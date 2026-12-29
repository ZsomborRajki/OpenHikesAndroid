package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchCommandOutcome
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneLinkReceiver
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * One attempt of the background retry, and the sends nobody asked for around it, in a process of
 * the watch's app that WorkManager started for it (nothing read, nothing heard) or one already
 * running, against the real sender, recorder, and mirror of the phone's recording.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkBackgroundRetrierTest {
    private val clock = TestClock(START_MILLIS)
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()
    private val phone = PhoneDouble()
    private lateinit var sender: WatchWalkSender
    private lateinit var mirror: PhoneRecordingRepository
    private lateinit var receiver: PhoneLinkReceiver
    private lateinit var recorder: WatchRecorder
    private var processJob: Job? = null

    /** Runs once, as a check of the sender's has refreshed what it goes by: only its last lookup is left. */
    private var afterNextRefresh: () -> Unit = {}

    /** Runs once, after the sender has found the phone and before the mirror can look it up. */
    private var beforeNextRefresh: () -> Unit = {}

    /** The real check, with hooks either side of the refresh. */
    private inner class CheckWithHook(private val check: WatchWalkRecordingCheck) : WatchWalkRecordingCheck by check {
        override suspend fun refreshIfUnknown() {
            beforeNextRefresh()
            beforeNextRefresh = {}
            check.refreshIfUnknown()
            val hook = afterNextRefresh
            afterNextRefresh = {}
            hook()
        }
    }

    /**
     * The phone, in reach unless told otherwise. Its app answers an ask for its reading only while
     * it records, as the real one does, and stores every walk offered to it unless it cannot now.
     */
    private inner class PhoneDouble : WearableMessageLink {
        var nearby = true
        var recording: WatchPhoneRecordingState? = null
        var canStore = true
        var afterStore: () -> Unit = {}

        /** Runs once, as the phone is next looked up: what else the watch does meanwhile. */
        var onNextLookup: suspend () -> Unit = {}
        val sent = mutableListOf<String>()
        val stored = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> {
            val meanwhile = onNextLookup
            onNextLookup = {}
            meanwhile()
            return if (nearby && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()
        }

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (!nearby) return false
            sent += path
            when (path) {
                WatchLinkPaths.RECORDING_REQUEST -> recording?.let { receiver.receive(reading(it)) }
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(payload)?.let { offer ->
                    val answer = if (canStore) {
                        stored += offer.walkId
                        afterStore()
                        WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                    } else {
                        WatchWalkAnswer.Unavailable(offer.walkId, offer.digest)
                    }
                    sender.receive(
                        WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                    )
                }
            }
            return true
        }
    }

    private fun reading(state: WatchPhoneRecordingState, at: Long = 1L, ended: Boolean = false) = WearableMessage(
        sourceNodeId = PHONE,
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(
            WatchPhoneRecording(state = state, updatedAtEpochMillis = at, recordingEnded = ended)
        )
    )

    /**
     * A process of the watch's app as it starts: the journal is being read, as the app's start
     * reads it, and nothing has asked for a round.
     */
    private fun TestScope.process(): WatchWalkBackgroundRetrier {
        val hikeClock = HikeClock(clock)
        processJob?.cancel()
        val job = SupervisorJob(backgroundScope.coroutineContext[Job])
        processJob = job
        val scope = CoroutineScope(backgroundScope.coroutineContext + job)
        val io = UnconfinedTestDispatcher(testScheduler)
        mirror = PhoneRecordingRepository(phone, clock, scope)
        val recordingCheck = CheckWithHook(WatchAndPhoneRecordingCheck({ recorder }, mirror, clock))
        sender = WatchWalkSender(phone, outbox, FakeWatchWalkRetryScheduler(), recordingCheck, 1L, io, scope)
        receiver = PhoneLinkReceiver(mirror, sender)
        val follow = TrailFollowController(
            trails = WatchTrailRepository(phone, InMemoryWatchTrailStore(), clock, scope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = scope
        )
        recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = mirror,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = scope
        )
        recorder.load()
        return WatchWalkBackgroundRetrier(sender, recorder)
    }

    @Test
    fun aProcessStartedForTheAttemptWaitsForTheJournalAsksThePhoneAndDelivers() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()

        val again = retrier.attempt()

        assertThat(again).isFalse()
        assertThat(outbox.walkIds).isEmpty()
        assertThat(phone.stored).containsExactly("walk-1")
        // Nothing was heard from the phone in this process: it was asked before anything went.
        assertThat(phone.sent.first()).isEqualTo(WatchLinkPaths.RECORDING_REQUEST)
    }

    @Test
    fun aRecordingOnTheWatchSendsNothingAndTriesAgainUntilTheWalksAttemptsAreSpent() = runTest {
        val retrier = process()
        startWatchRecording()
        outbox.put(WatchRecordingFixtures.walk(id = "earlier", startedAt = START_MILLIS - 86_400_000L))
        phone.sent.clear()

        val again = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS).map { retrier.attempt() }

        assertThat(again).containsExactly(true, true, true, false).inOrder()
        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("earlier")
    }

    @Test
    fun aPhoneRecordingTheWatchHeardOfSendsNothingAndTriesAgain() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        runCurrent()
        receiver.receive(reading(WatchPhoneRecordingState.RECORDING))

        assertThat(retrier.attempt()).isTrue()

        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aPhoneRecordingThisProcessHadToAskAboutSendsNothing() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.recording = WatchPhoneRecordingState.PAUSED
        val retrier = process()

        assertThat(retrier.attempt()).isTrue()

        assertThat(phone.sent).containsExactly(WatchLinkPaths.RECORDING_REQUEST)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun anAttemptWhileThePhoneIsAskedAgainWaitsForItsAnswer() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        mirror.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        // The phone began recording since, and the push that said so was lost: the next ask tells.
        mirror.requestReading()
        runCurrent()

        val again = async { retrier.attempt() }
        runCurrent()
        assertThat(phone.offers()).isEqualTo(0)
        receiver.receive(reading(WatchPhoneRecordingState.RECORDING))

        assertThat(again.await()).isTrue()
        assertThat(phone.offers()).isEqualTo(0)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    /** The phone was asked and stayed silent: as far as this process knows, it records nothing. */
    private fun TestScope.settledAsNotRecording() {
        mirror.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        assertThat(mirror.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(mirror.state.value.isAwaitingAnswer).isFalse()
    }

    /** The process's own next try comes, and nothing keeps it from delivering. */
    private fun TestScope.assertDeliveredByTheNextRound() {
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + ROUND_MILLIS)
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aPhoneAskedDuringTheLastLookupIsSentNothingUntilItHasAnswered() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        settledAsNotRecording()
        // Another surface asks after the round last waited, while it looks the phone up once more.
        afterNextRefresh = { phone.onNextLookup = { mirror.requestReading() } }

        assertThat(retrier.attempt()).isTrue()

        assertThat(mirror.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(mirror.state.value.isAwaitingAnswer).isTrue()
        assertThat(phone.offers()).isEqualTo(0)

        receiver.receive(reading(WatchPhoneRecordingState.IDLE))
        assertDeliveredByTheNextRound()
    }

    @Test
    fun aPhoneWhoseAnswerDoesNotComeInTimeIsSentNothingUntilItHasAnswered() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        settledAsNotRecording()
        mirror.requestReading()
        val again = async { retrier.attempt() }

        // Asked once more meanwhile, so its silence is counted from later than the round waits.
        advanceTimeBy(4_000L)
        mirror.requestReading()
        advanceTimeBy(3_000L)

        assertThat(again.isCompleted).isTrue()
        assertThat(again.await()).isTrue()
        assertThat(mirror.state.value.isAwaitingAnswer).isTrue()
        assertThat(phone.offers()).isEqualTo(0)

        assertDeliveredByTheNextRound()
    }

    @Test
    fun anAppThatAsksEveryMinuteHoldsNoUnaskedRoundForGood() = runTest {
        val retrier = process()
        // The phone's screen is open on the watch, and each round begins just as it asks.
        backgroundScope.launch {
            while (true) {
                clock.advanceMonotonicBy(Duration.ofMillis(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS))
                mirror.requestReading()
                delay(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS)
            }
        }
        runCurrent()

        repeat(5) { round ->
            assertThat(mirror.state.value.isAwaitingAnswer).isTrue()
            outbox.put(WatchRecordingFixtures.walk(id = "walk-$round"))
            val again = async { retrier.attempt() }
            advanceTimeBy(ROUND_MILLIS)
            assertThat(again.await()).isFalse()
            assertThat(phone.stored).contains("walk-$round")
            advanceTimeBy(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS - ROUND_MILLIS)
            runCurrent()
        }
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAskTheLinkNeverFinishesHoldsNoUnaskedRoundForGood() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        settledAsNotRecording()
        phone.onNextLookup = { awaitCancellation() }
        mirror.requestReading()
        runCurrent()

        assertThat(retrier.attempt()).isTrue()
        assertThat(phone.offers()).isEqualTo(0)

        // Nothing else on the watch asks: the round after a minute asks again itself.
        clock.advanceMonotonicBy(Duration.ofMillis(WatchMirrorPublication.WATCH_REQUEST_INTERVAL_MILLIS))
        assertDeliveredByTheNextRound()
    }

    @Test
    fun withNoPhoneInReachTheRetryEndsWithoutAMessage() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.nearby = false
        val retrier = process()

        assertThat(retrier.attempt()).isFalse()

        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aPhoneThatCannotStoreNowIsTriedFourTimesAndTheWalkStays() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.canStore = false
        val retrier = process()

        val again = (1..WatchWalkBackgroundRetry.MAX_ATTEMPTS).map { retrier.attempt() }

        assertThat(again).containsExactly(true, true, true, false).inOrder()
        val offers = phone.sent.count { it == WatchLinkPaths.WALK_OFFER }
        assertThat(offers).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aWalkThatHasHadItsAttemptsStartsNoMoreEvenInAFreshProcess() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.canStore = false
        repeat(WatchWalkBackgroundRetry.MAX_ATTEMPTS) { process().attempt() }
        phone.sent.clear()

        assertThat(process().attempt()).isFalse()

        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aPhoneRecordingThatStartsAfterAFailedAttemptHoldsBackEveryUnaskedSendUntilItEnds() = runTest {
        holdsBackEveryUnaskedSendUntilTheRecordingEnds(
            start = { receiver.receive(reading(WatchPhoneRecordingState.RECORDING)) },
            end = { receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 2L)) }
        )
    }

    @Test
    fun aWatchRecordingThatStartsAfterAFailedAttemptHoldsBackEveryUnaskedSendUntilItEnds() = runTest {
        holdsBackEveryUnaskedSendUntilTheRecordingEnds(
            start = { startWatchRecording() },
            // Stop on a walk too short to keep: it keeps nothing, and asks for no send.
            end = {
                recorder.stop()
                runCurrent()
                assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))
            }
        )
    }

    /**
     * An attempt's send fails, and a recording starts. Then each send nobody asked for comes: the
     * process's own retry the attempt left, the phone coming back in reach, and the next attempt.
     * The phone could store the walk now, but none of them sends it. The recording ends, and the
     * stop delivers it before the process's next retry.
     */
    private suspend fun TestScope.holdsBackEveryUnaskedSendUntilTheRecordingEnds(
        start: suspend TestScope.() -> Unit,
        end: suspend TestScope.() -> Unit
    ) {
        outbox.put(WatchRecordingFixtures.walk())
        phone.canStore = false
        val retrier = process()
        assertThat(retrier.attempt()).isTrue()
        val offers = phone.offers()
        assertThat(offers).isEqualTo(1)

        start()
        phone.canStore = true

        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + ROUND_MILLIS)
        assertThat(phone.offers()).isEqualTo(offers)
        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        advanceTimeBy(ROUND_MILLIS)
        assertThat(phone.offers()).isEqualTo(offers)
        assertThat(retrier.attempt()).isTrue()
        assertThat(phone.offers()).isEqualTo(offers)
        assertThat(outbox.walkIds).containsExactly("walk-1")

        end()
        runCurrent()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aStoppedPushDeliversEvenInAFreshProcessAfterTheBackgroundAttemptsAreSpent() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.recording = WatchPhoneRecordingState.RECORDING
        val retrier = process()
        repeat(WatchWalkBackgroundRetry.MAX_ATTEMPTS) { retrier.attempt() }
        assertThat(retrier.attempt()).isFalse()
        assertThat(phone.offers()).isEqualTo(0)

        process()
        phone.recording = null
        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 2L, ended = true))
        runCurrent()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun duplicateAndStaleStopsAndIdleRefreshesDoNotStartAnotherRound() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        phone.canStore = false
        process()
        val stopped = reading(WatchPhoneRecordingState.IDLE, at = 2L, ended = true)

        receiver.receive(stopped)
        runCurrent()
        assertThat(phone.offers()).isEqualTo(1)

        receiver.receive(stopped)
        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 3L))
        receiver.receive(reading(WatchPhoneRecordingState.RECORDING, at = 5L))
        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 4L, ended = true))
        runCurrent()

        assertThat(phone.offers()).isEqualTo(1)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aStoppedPushStillStartsARoundAfterALaterIdleCommandReply() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        process()
        receiver.receive(reading(WatchPhoneRecordingState.RECORDING))
        receiver.receive(
            WearableMessage(
                sourceNodeId = PHONE,
                path = WatchLinkPaths.COMMAND_OUTCOME,
                payload = WatchLinkCodec.encodeOutcome(WatchCommandOutcome("stop", WatchPhoneRecording.idle(3L)))
            )
        )
        runCurrent()
        assertThat(phone.offers()).isEqualTo(0)

        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 2L, ended = true))
        runCurrent()
        assertThat(phone.stored).containsExactly("walk-1")
    }

    @Test
    fun aRecordingRestartDuringTheEndRoundHoldsTheRemainingWalkUntilTheNextStop() = runTest {
        outbox.put(WatchRecordingFixtures.walk(id = "first"))
        outbox.put(WatchRecordingFixtures.walk(id = "second", startedAt = START_MILLIS + 100L))
        process()
        phone.afterStore = { receiver.receive(reading(WatchPhoneRecordingState.RECORDING, at = 3L)) }

        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 2L, ended = true))
        runCurrent()

        assertThat(phone.stored).containsExactly("first")
        assertThat(outbox.walkIds).containsExactly("second")

        phone.afterStore = {}
        receiver.receive(reading(WatchPhoneRecordingState.IDLE, at = 4L, ended = true))
        runCurrent()
        assertThat(phone.stored).containsExactly("first", "second").inOrder()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anExpiredRecordingIsCheckedBeforeAnAutomaticOffer() = runTest {
        checkExpiredAnswer(WatchPhoneRecordingState.RECORDING)
    }

    @Test
    fun anExpiredIdleAnswerIsCheckedBeforeAnAutomaticOffer() = runTest {
        checkExpiredAnswer(WatchPhoneRecordingState.IDLE)
    }

    private fun TestScope.withExpiredAnswer(previous: WatchPhoneRecordingState): WatchWalkBackgroundRetrier {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        receiver.receive(reading(previous))
        runCurrent()
        clock.advanceMonotonicBy(Duration.ofMillis(HeldPhoneRecording.EXPIRY_MILLIS))
        advanceTimeBy(HeldPhoneRecording.EXPIRY_MILLIS)
        runCurrent()
        assertThat(mirror.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(mirror.state.value.isSettledAt(clock.monotonicMillis())).isFalse()
        // Expiry itself is no stop and must not start a round.
        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")
        return retrier
    }

    private suspend fun TestScope.checkExpiredAnswer(previous: WatchPhoneRecordingState) {
        val retrier = withExpiredAnswer(previous)
        phone.recording = WatchPhoneRecordingState.RECORDING

        assertThat(retrier.attempt()).isTrue()

        assertThat(phone.sent).containsExactly(WatchLinkPaths.RECORDING_REQUEST)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aStalledRefreshAfterExpiryReleasesTheRoundForAnExplicitSend() = runTest {
        val retrier = withExpiredAnswer(WatchPhoneRecordingState.IDLE)
        beforeNextRefresh = { phone.onNextLookup = { awaitCancellation() } }

        val again = async { retrier.attempt() }
        advanceTimeBy(6_000L)
        assertThat(again.isCompleted).isFalse()
        runCurrent()

        assertThat(again.isCompleted).isTrue()
        assertThat(again.await()).isTrue()
        assertThat(mirror.state.value.isAwaitingAnswer).isTrue()
        assertThat(phone.sent).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")

        sender.send()
        runCurrent()

        assertThat(phone.sent).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aFreshIdleAnswerAllowsAnOfferWithoutAnotherRequest() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        receiver.receive(reading(WatchPhoneRecordingState.IDLE))

        assertThat(retrier.attempt()).isFalse()

        assertThat(phone.sent).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAnswerExpiringDuringTheLastLookupHoldsTheOffer() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val retrier = process()
        settledAsNotRecording()
        afterNextRefresh = {
            phone.onNextLookup = { clock.advanceMonotonicBy(Duration.ofMillis(HeldPhoneRecording.EXPIRY_MILLIS)) }
        }

        assertThat(retrier.attempt()).isTrue()

        assertThat(phone.offers()).isEqualTo(0)
        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun anExplicitSendStillDeliversDuringAPhoneRecording() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        process()
        receiver.receive(reading(WatchPhoneRecordingState.RECORDING))

        sender.send()
        runCurrent()

        assertThat(phone.sent).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(outbox.walkIds).isEmpty()
    }

    /** Starts a recording on the watch; the phone stays silent, so the Start goes ahead. */
    private fun TestScope.startWatchRecording() {
        recorder.start()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Active::class.java)
    }

    private fun PhoneDouble.offers(): Int = sent.count { it == WatchLinkPaths.WALK_OFFER }

    private companion object {
        const val PHONE = "phone"

        /** Long enough for a round to ask the phone whether it records and hear its silence. */
        const val ROUND_MILLIS = PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 2_000L
    }
}
