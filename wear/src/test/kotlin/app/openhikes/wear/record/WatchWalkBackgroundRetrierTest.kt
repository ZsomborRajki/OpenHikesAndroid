package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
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
    private lateinit var recorder: WatchRecorder

    /**
     * The phone, in reach unless told otherwise. Its app answers an ask for its reading only while
     * it records, as the real one does, and stores every walk offered to it unless it cannot now.
     */
    private inner class PhoneDouble : WearableMessageLink {
        var nearby = true
        var recording: WatchPhoneRecordingState? = null
        var canStore = true
        val sent = mutableListOf<String>()
        val stored = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (nearby && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (!nearby) return false
            sent += path
            when (path) {
                WatchLinkPaths.RECORDING_REQUEST -> recording?.let { mirror.receive(reading(it)) }
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(payload)?.let { offer ->
                    val answer = if (canStore) {
                        stored += offer.walkId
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

    private fun reading(state: WatchPhoneRecordingState) = WearableMessage(
        sourceNodeId = PHONE,
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(WatchPhoneRecording(state = state, updatedAtEpochMillis = 1L))
    )

    /**
     * A process of the watch's app as it starts: the journal is being read, as the app's start
     * reads it, and nothing has asked for a round.
     */
    private fun TestScope.process(): WatchWalkBackgroundRetrier {
        val io = UnconfinedTestDispatcher(testScheduler)
        mirror = PhoneRecordingRepository(phone, clock, backgroundScope)
        val recordingCheck = WatchAndPhoneRecordingCheck({ recorder }, mirror)
        sender = WatchWalkSender(phone, outbox, FakeWatchWalkRetryScheduler(), recordingCheck, 1L, io, backgroundScope)
        val follow = TrailFollowController(
            trails = WatchTrailRepository(phone, InMemoryWatchTrailStore(), clock, backgroundScope),
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
            },
            clock = clock,
            scope = backgroundScope
        )
        recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            phone = mirror,
            follow = follow,
            sender = sender,
            units = { DistanceUnit.METRIC },
            clock = clock,
            ioDispatcher = io,
            scope = backgroundScope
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
        mirror.receive(reading(WatchPhoneRecordingState.RECORDING))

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
            start = { mirror.receive(reading(WatchPhoneRecordingState.RECORDING)) },
            end = { mirror.receive(reading(WatchPhoneRecordingState.IDLE)) }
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
     * process's next retry delivers it without the hiker doing anything.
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
        advanceTimeBy(WatchWalkRetryPolicy.MAX_DELAY_MILLIS + ROUND_MILLIS)
        assertThat(phone.stored).containsExactly("walk-1")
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
