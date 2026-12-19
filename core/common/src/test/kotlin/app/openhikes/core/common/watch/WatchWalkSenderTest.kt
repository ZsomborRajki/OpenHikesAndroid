package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkChunk
import app.openhikes.core.model.WatchWalkRetryOutcome
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkRetrySituation
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import java.util.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderTest {
    private val outbox = InMemoryWatchWalkOutbox()
    private val phone = PhoneDouble()
    private lateinit var retries: FakeWatchWalkRetryScheduler
    private lateinit var sender: WatchWalkSender

    /** Whether a recording is under way on the watch or the phone, and how often a round asked. */
    private var recording = false
    private var recordingChecks = 0
    private val recordingCheck = WatchWalkRecordingCheck {
        recordingChecks += 1
        recording
    }

    /**
     * The phone's side of the transfer, kept as small as the protocol allows: chunks in order, the
     * digest checked, and an answer for each message unless told to stay silent.
     */
    private inner class PhoneDouble : WearableMessageLink {
        var nearby = true
        var answers = true
        var verdict: ((WatchWalk) -> WatchWalkAnswer?)? = null
        var beforeOffer: () -> Unit = {}
        var beforePeers: suspend () -> Unit = {}
        var afterStored: () -> Unit = {}
        val stored = mutableMapOf<String, WatchWalk>()
        val received = mutableMapOf<String, ByteArray>()
        val paths = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> {
            beforePeers()
            return if (nearby && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()
        }

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (!nearby) return false
            if (path == WatchLinkPaths.WALK_OFFER) beforeOffer()
            paths += path
            val answer = when (path) {
                WatchLinkPaths.WALK_OFFER -> WatchWalkTransferCodec.decodeOffer(payload)?.let { offer ->
                    if (offer.walkId in stored) {
                        WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                    } else {
                        val have = received[offer.walkId]?.size ?: 0
                        WatchWalkAnswer.Next(offer.walkId, offer.digest, have / WatchWalkTransfer.CHUNK_BYTES)
                    }
                }
                WatchLinkPaths.WALK_CHUNK -> WatchWalkTransferCodec.decodeChunk(payload)?.let(::take)
                else -> null
            }
            if (answers && answer != null) {
                sender.receive(
                    WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                )
            }
            return true
        }

        /** Stages a chunk; the last one makes the walk, which the phone stores unless told otherwise. */
        private fun take(chunk: WatchWalkChunk): WatchWalkAnswer {
            val so = (received[chunk.walkId] ?: ByteArray(0)) + chunk.bytes
            received[chunk.walkId] = so
            if (so.size < chunk.byteCount) return WatchWalkAnswer.Next(chunk.walkId, chunk.digest, chunk.index + 1)
            check(WatchWalkCodec.digest(so) == chunk.digest)
            val walk = checkNotNull(WatchWalkCodec.decode(so))
            // Like the phone, which lets go of what it staged once it answers.
            received.remove(walk.id)
            return verdict?.invoke(walk) ?: WatchWalkAnswer.Stored(walk.id, chunk.digest).also {
                stored[walk.id] = walk
                afterStored()
            }
        }
    }

    /** A new process of the watch's app; the retry, like WorkManager, outlives the last one. */
    private fun TestScope.started(
        watchVersion: Long = WATCH_VERSION,
        scope: CoroutineScope = backgroundScope
    ): WatchWalkSender = WatchWalkSender(
        link = phone,
        outbox = outbox,
        retryScheduler = retryScheduler(),
        recordingCheck = recordingCheck,
        appVersion = watchVersion,
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        scope = scope
    ).also {
        sender = it
        // The recorder has read its journal and records nothing.
        it.hold(WatchQueueHold.None)
    }

    private fun TestScope.retryScheduler(): FakeWatchWalkRetryScheduler {
        if (!::retries.isInitialized) retries = FakeWatchWalkRetryScheduler { currentTime }
        return retries
    }

    @Test
    fun aKeptWalkCrossesAndIsLetGoOnlyOnceThePhoneStoredIt() = runTest {
        val walk = longWalk()
        outbox.put(walk)
        val sender = started()

        sender.send()
        runCurrent()

        assertThat(phone.paths.count { it == WatchLinkPaths.WALK_CHUNK }).isAtLeast(2)
        assertThat(phone.stored[walk.id]).isEqualTo(walk)
        assertThat(outbox.walkIds).isEmpty()
        assertThat(sender.waiting.value.waitingIds).isEmpty()
    }

    @Test
    fun walksGoOldestFirst() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "later", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        outbox.put(WatchWalkFixtures.walk(id = "earlier"))
        val order = mutableListOf<String>()
        phone.verdict = { walk ->
            order += walk.id
            null
        }

        started().send()
        runCurrent()

        assertThat(order).containsExactly("earlier", "later").inOrder()
    }

    @Test
    fun withNoPhoneInReachTheWalkWaitsAndIsTriedAgainAfterAMinute() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.nearby = false
        val sender = started()

        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.waitingIds).containsExactly("walk-1")

        phone.nearby = true
        advanceTimeBy(59_000L)
        assertThat(outbox.walkIds).containsExactly("walk-1")
        advanceTimeBy(2_000L)

        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAnswerLostOnTheWayKeepsTheWalkForTheNextRound() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.answers = false
        val sender = started()

        sender.send()
        advanceTimeBy(30_000L)
        assertThat(outbox.walkIds).containsExactly("walk-1")

        phone.answers = true
        advanceTimeBy(60_000L)

        assertThat(outbox.walkIds).isEmpty()
        assertThat(phone.stored).containsKey("walk-1")
    }

    @Test
    fun aPhoneThatCannotStoreNowKeepsTheWalkOnTheWatch() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { WatchWalkAnswer.Unavailable(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it))) }
        val sender = started()

        sender.send()
        runCurrent()

        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aRejectedWalkIsKeptShownAndNotSentAgainEvenAfterTheWatchAppRestarts() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { WatchWalkAnswer.Rejected(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it)), 7L) }
        val sender = started()
        sender.send()
        runCurrent()
        val offers = phone.paths.count { it == WatchLinkPaths.WALK_OFFER }

        sender.send()
        advanceTimeBy(3_600_000L)
        // The watch app's process dies; the next one starts a round as the app starts.
        val restarted = started()
        restarted.send()
        advanceTimeBy(3_600_000L)

        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(restarted.waiting.value.rejectedIds).containsExactly("walk-1")
        assertThat(phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(offers)
    }

    @Test
    fun aRejectedWalkIsOfferedAgainOnceThePhonesAppOrTheWatchsAppChanged() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { WatchWalkAnswer.Rejected(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it)), 7L) }
        started().send()
        runCurrent()

        // The same phone app asks for walks: nothing changed, nothing is sent.
        sender.receive(
            WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(7L))
        )
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")

        // An updated phone app asks: the walk is offered, and this phone takes it.
        phone.verdict = null
        sender.receive(
            WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(8L))
        )
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()

        // And a watch app updated since a rejection offers the walk again by itself.
        outbox.put(WatchWalkFixtures.walk(id = "walk-2"))
        phone.verdict = { WatchWalkAnswer.Rejected(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it)), 8L) }
        sender.send()
        runCurrent()
        phone.verdict = null
        started(watchVersion = WATCH_VERSION + 1).send()
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun theHikerCanTryARejectedWalkAgainOrDiscardIt() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "first"))
        outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        phone.verdict = { WatchWalkAnswer.Rejected(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it)), 7L) }
        val sender = started()
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("first", "second")

        sender.discardRejected("first")
        runCurrent()
        assertThat(outbox.walkIds).containsExactly("second")

        phone.verdict = null
        sender.retryRejected()
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
        assertThat(phone.stored.keys).containsExactly("second")
    }

    @Test
    fun discardingAnOldRejectionKeepsTheReplacementWalk() = runTest {
        val walk = WatchWalkFixtures.walk()
        outbox.put(walk)
        phone.verdict = { WatchWalkAnswer.Rejected(it.id, WatchWalkCodec.digest(WatchWalkCodec.encode(it)), 7L) }
        val sender = started()
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly(walk.id)

        val replacement = walk.copy(
            endedAtEpochMillis = walk.endedAtEpochMillis + 1_000L,
            points = walk.points + walk.points.last().copy(timestampEpochMillis = walk.endedAtEpochMillis + 1_000L)
        )
        outbox.put(replacement)
        sender.discardRejected(walk.id)
        runCurrent()

        assertThat(outbox.walk(walk.id)).isEqualTo(replacement)
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun onlyAWalkThePhoneRejectedCanBeDiscardedFromHere() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.nearby = false
        val sender = started()
        sender.send()
        runCurrent()

        sender.discardRejected("walk-1")
        runCurrent()

        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aWalkThePhoneAlreadyHasIsLetGoWithoutSendingItAgain() = runTest {
        val walk = WatchWalkFixtures.walk()
        phone.stored[walk.id] = walk
        outbox.put(walk)

        started().send()
        runCurrent()

        assertThat(phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneAskingForWalksStartsARound() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        val sender = started()

        sender.receive(
            WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(1L))
        )
        runCurrent()

        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneComingBackInReachStartsARound() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        val sender = started()

        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()

        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAnswerForAnotherWalkIsNotTakenForThisOne() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.answers = false
        val sender = started()
        sender.send()
        runCurrent()

        sender.receive(
            WearableMessage(
                PHONE,
                WatchLinkPaths.WALK_ANSWER,
                WatchWalkTransferCodec.encodeAnswer(WatchWalkAnswer.Stored("walk-2", "a".repeat(64)))
            )
        )
        advanceTimeBy(25_000L)

        assertThat(outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun nothingGoesUntilTheRecorderHasReadItsJournalAndThenARoundRunsByItself() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        val sender = WatchWalkSender(
            phone,
            outbox,
            retryScheduler(),
            recordingCheck,
            WATCH_VERSION,
            UnconfinedTestDispatcher(testScheduler),
            backgroundScope
        )
        this@WatchWalkSenderTest.sender = sender

        sender.send()
        runCurrent()
        assertThat(phone.paths).isEmpty()

        sender.hold(WatchQueueHold.None)
        runCurrent()

        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun theWalkTheRecorderHoldsIsNeverOfferedAndTheOthersAre() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "held"))
        outbox.put(WatchWalkFixtures.walk(id = "other", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        val sender = started()
        sender.hold(WatchQueueHold.Walk("held"))

        sender.send()
        advanceTimeBy(3_600_000L)

        assertThat(outbox.walkIds).containsExactly("held")
        assertThat(phone.stored.keys).containsExactly("other")

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun theAppsProcessStartingIsNotByItselfAnAskSoItSendsNothing() = runTest {
        outbox.put(WatchWalkFixtures.walk())

        // WorkManager, the tile, or a push from the phone started the process; the recorder read its
        // journal and let every walk go.
        val sender = started()
        advanceTimeBy(3_600_000L)
        assertThat(phone.paths).isEmpty()

        sender.send()
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun anAskArmsTheBackgroundRetryBeforeItsFirstMessageAndARoundThatDeliversLetsItGo() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.answers = false
        val sender = started()

        sender.send()
        runCurrent()
        // Armed while the first message waits for its answer: a process ended now is retried too.
        assertThat(retries.isArmed).isTrue()
        assertThat(phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)

        phone.answers = true
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + ANSWER_WAIT_MILLIS)

        assertThat(outbox.walkIds).isEmpty()
        assertThat(retries.isArmed).isFalse()
    }

    @Test
    fun withNoPhoneInReachNothingIsArmedForItsComingBackStartsARoundOfItsOwn() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.nearby = false
        val sender = started()

        sender.send()
        advanceTimeBy(3_600_000L)
        assertThat(retries.timesArmed).isEqualTo(0)

        phone.nearby = true
        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aWalkWhoseSendFailedIsRetriedOnceTheWatchsProcessHasDied() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        val firstProcess = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        started(scope = firstProcess).send()
        runCurrent()
        assertThat(outbox.walkIds).containsExactly("walk-1")
        assertThat(retries.isArmed).isTrue()

        // The system ends the process, and its own retries with it; the phone can store again.
        firstProcess.cancel()
        phone.verdict = null
        val offers = phone.paths.size
        advanceTimeBy(WatchWalkBackgroundRetry.delayBeforeMillis(1) - 1)
        assertThat(retries.isDue).isFalse()
        assertThat(phone.paths).hasSize(offers)

        advanceTimeBy(1)
        assertThat(retries.isDue).isTrue()
        // WorkManager starts a process for the attempt, which sends nothing until the attempt runs.
        val retrying = started()
        runCurrent()
        assertThat(phone.paths).hasSize(offers)
        val outcome = retries.runAttemptFor(retrying)

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
        assertThat(phone.stored.keys).containsExactly("walk-1")
        assertThat(retries.isArmed).isFalse()
    }

    @Test
    fun anAttemptAsksAboutRecordingsOnlyOnceAWalkWaitsAndAPhoneIsInReachAndThenSendsNothing() = runTest {
        val sender = started()
        recording = true

        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)
        outbox.put(WatchWalkFixtures.walk())
        phone.nearby = false
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
        assertThat(recordingChecks).isEqualTo(0)

        phone.nearby = true
        val held = sender.retryInBackground()
        assertThat(held).isEqualTo(WatchWalkRetryOutcome(WatchWalkRetrySituation.RECORDING, attemptsLeft = true))
        assertThat(recordingChecks).isEqualTo(1)
        assertThat(phone.paths).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")

        recording = false
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aWalkTheRecorderHoldsIsNothingToOfferAndGoesOnceTheHoldLetsGo() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        val sender = started()
        sender.hold(WatchQueueHold.Walk("walk-1"))

        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun eachVersionOfAWalkGetsFourAttemptsAndAPhoneThatKeepsAskingBuysNoMore() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        started().send()
        runCurrent()

        val attempts = runAttemptsWhileArmed()
        assertThat(attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(outbox.retryCount("walk-1")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        // The phone's app keeps dying and starting, asking each time; the watch's process dies too.
        val armed = retries.timesArmed
        repeat(3) {
            inANewProcess { sender ->
                sender.receive(
                    WearableMessage(PHONE, WatchLinkPaths.WALK_REQUEST, WatchWalkTransferCodec.encodeWalkRequest(1L))
                )
                runCurrent()
            }
        }
        advanceTimeBy(4 * 3_600_000L)
        // Each ask sent the walk, as before, but armed nothing: the version has had its attempts.
        assertThat(retries.timesArmed).isEqualTo(armed)
        assertThat(retries.isArmed).isFalse()
        assertThat(outbox.retryCount("walk-1")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        // Nothing is lost: the walk still crosses at the next ask that finds the phone able.
        phone.verdict = null
        started().send()
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aSecondWalkStoppedDuringTheRetryStartsTheScheduleOverAndGetsItsOwnFourAttempts() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "first"))
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()
        repeat(2) {
            advanceUntilDue()
            retries.runAttemptFor(sender)
        }
        assertThat(outbox.retryCount("first")?.attempts).isEqualTo(2)

        // Stop keeps a second walk and asks; its send fails too, and starts the schedule over.
        outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        sender.send()
        runCurrent()
        assertThat(retries.attemptsRun).isEqualTo(0)
        advanceTimeBy(WatchWalkBackgroundRetry.FIRST_DELAY_MILLIS - 1)
        assertThat(retries.isDue).isFalse()

        // The first has two attempts left, the second four: four more attempts, then the retry ends.
        val more = runAttemptsWhileArmed()
        assertThat(more).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(outbox.retryCount("first")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(outbox.retryCount("second")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(outbox.walkIds).containsExactly("first", "second").inOrder()
    }

    @Test
    fun aWalkWhoseSendFailsWhileTheLastAttemptRunsIsTriedAgainByThatAttemptsSchedule() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "first"))
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()
        repeat(WatchWalkBackgroundRetry.MAX_ATTEMPTS - 1) {
            advanceUntilDue()
            retries.runAttemptFor(sender)
        }

        // During the first's last attempt, Stop keeps a second walk and asks: its round arms nothing,
        // since an attempt runs, and the attempt's own outcome carries the schedule on.
        advanceUntilDue()
        val armed = retries.timesArmed
        var stopped = false
        phone.beforeOffer = {
            if (!stopped) {
                stopped = true
                outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
                sender.send()
            }
        }
        val last = retries.runAttemptFor(sender)
        assertThat(retries.timesArmed).isEqualTo(armed)
        assertThat(outbox.retryCount("first")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(last.triesAgain).isTrue()
        assertThat(retries.isArmed).isTrue()

        phone.verdict = null
        advanceUntilDue()
        assertThat(retries.runAttemptFor(sender).situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aRoundLeftToAnAttemptThatEndsTheRetryWithoutReadingItsWalkIsArmedAsTheAttemptEnds() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "first"))
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()
        advanceUntilDue()

        // While the attempt asks whether the phone is in reach, Stop keeps a second walk and asks:
        // its round finds the phone, leaves the schedule to the attempt, and fails. The phone is
        // gone by the time the attempt hears back, so the attempt ends the retry without reading
        // that round's walk; it arms the schedule the round left to it.
        var stopped = false
        phone.beforePeers = {
            if (!stopped) {
                stopped = true
                outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
                sender.send()
                runCurrent()
                phone.nearby = false
            }
        }
        val outcome = retries.runAttemptFor(sender)

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
        assertThat(phone.paths).contains(WatchLinkPaths.WALK_OFFER)
        assertThat(retries.isArmed).isTrue()
        assertThat(outbox.walkIds).containsExactly("first", "second").inOrder()
    }

    @Test
    fun aRoundThatDeliversWhileAnAttemptRunsLeavesTheRetryToTheAttemptsOwnOutcome() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()
        phone.verdict = null
        val disarms = retries.disarms

        // An ask arrives while the attempt runs: its round delivers, and lets go of nothing.
        phone.beforeOffer = { sender.send() }
        val outcome = sender.retryInBackground()

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outcome.triesAgain).isFalse()
        assertThat(retries.disarms).isEqualTo(disarms)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aRecordingThatStartsAfterAFailedAttemptHoldsBackTheProcesssOwnRetryUntilItEnds() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        val sender = started()
        assertThat(retries.runAttemptFor(sender).situation).isEqualTo(WatchWalkRetrySituation.LEFT_UNSENT)
        val offers = phone.paths.count { it == WatchLinkPaths.WALK_OFFER }

        // The attempt left the process's own retry behind; a recording starts before it comes due.
        recording = true
        phone.verdict = null
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + WatchWalkRetryPolicy.delayMillis(2) + 1_000L)
        assertThat(recordingChecks).isAtLeast(2)
        assertThat(phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(offers)

        // The recording ends; the process's next retry sends, with nobody asking.
        recording = false
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(3))
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneComingBackInReachDuringARecordingSendsNothingAndTheRetryDeliversAfterIt() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        recording = true
        val process = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val sender = started(scope = process)

        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(phone.paths).isEmpty()
        // Armed all the same: the walk waits for the phone, which is in reach.
        assertThat(retries.isArmed).isTrue()

        // The process dies. The first attempt, in a process of its own, still finds the recording; a
        // later one, once the recording has ended, delivers with nobody asking.
        process.cancel()
        advanceUntilDue()
        val held = inANewProcess { retries.runAttemptFor(it) }
        assertThat(held.situation).isEqualTo(WatchWalkRetrySituation.RECORDING)
        assertThat(phone.paths).isEmpty()
        recording = false
        advanceUntilDue()
        assertThat(inANewProcess { retries.runAttemptFor(it) }.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aRecordingThatStartsMidRoundStopsAnUnaskedRoundBeforeItsNextMessage() = runTest {
        outbox.put(WatchWalkFixtures.walk(id = "first"))
        outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        val sender = started()
        phone.afterStored = { recording = true }

        val outcome = sender.retryInBackground()

        assertThat(outcome).isEqualTo(WatchWalkRetryOutcome(WatchWalkRetrySituation.RECORDING, attemptsLeft = true))
        assertThat(phone.stored.keys).containsExactly("first")
        assertThat(outbox.walkIds).containsExactly("second")
    }

    @Test
    fun anAskDuringARecordingSendsAsItAlwaysHas() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        recording = true
        val sender = started()

        sender.send()
        runCurrent()

        assertThat(outbox.walkIds).isEmpty()
        assertThat(recordingChecks).isEqualTo(0)
    }

    /** Runs the attempts as they come due, until the retry is let go or ends; how many ran. */
    private suspend fun TestScope.runAttemptsWhileArmed(): Int {
        var ran = 0
        while (retries.isArmed) {
            advanceUntilDue()
            retries.runAttemptFor(sender)
            ran += 1
            check(ran <= MAX_ATTEMPTS_IN_A_TEST)
        }
        return ran
    }

    /** Runs [block] in a process of the watch's app started for it, which ends with it. */
    private suspend fun <T> TestScope.inANewProcess(block: suspend (WatchWalkSender) -> T): T {
        val process = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        return try {
            block(started(scope = process))
        } finally {
            process.cancel()
        }
    }

    @Test
    fun thePhoneStoringOneVersionNeverDeletesTheLongerOneASavePutInItsPlaceMeanwhile() = runTest {
        val longer = WatchWalkFixtures.walk(id = "walk-b", points = 6)
        val shorter = longer.copy(
            endedAtEpochMillis = longer.points[3].timestampEpochMillis,
            points = longer.points.take(4)
        )
        outbox.put(shorter)
        // The phone has stored the shorter version, and its answer is on the way when a Save repairs it.
        phone.afterStored = {
            phone.afterStored = {}
            assertThat(outbox.put(longer)).isEqualTo("walk-b")
        }
        val sender = started()

        sender.send()
        runCurrent()

        assertThat(phone.stored["walk-b"]).isEqualTo(shorter)
        assertThat(outbox.walk("walk-b")).isEqualTo(longer)
        assertThat(sender.waiting.value.waitingIds).containsExactly("walk-b")
    }

    @Test
    fun anOutboxThatCannotBeListedIsNotTakenForAnEmptyOneAndIsTriedAgain() = runTest {
        val walk = WatchWalkFixtures.walk()
        outbox.put(walk)
        outbox.failListing = true
        val sender = started()

        sender.send()
        runCurrent()

        assertThat(phone.stored).isEmpty()
        assertThat(sender.waiting.value.isLoaded).isFalse()

        outbox.failListing = false
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + 1)
        runCurrent()

        assertThat(phone.stored).containsExactly(walk.id, walk)
        assertThat(outbox.walkIds).isEmpty()
    }

    /** Moves time on to the armed retry's next attempt. */
    private fun TestScope.advanceUntilDue() {
        while (retries.isArmed && !retries.isDue) advanceTimeBy(60_000L)
    }

    /** One attempt in [sender]'s process, as WorkManager's worker runs it. */
    private suspend fun FakeWatchWalkRetryScheduler.runAttemptFor(sender: WatchWalkSender): WatchWalkRetryOutcome {
        var outcome: WatchWalkRetryOutcome? = null
        runAttempt { sender.retryInBackground().also { outcome = it }.triesAgain }
        return checkNotNull(outcome)
    }

    private fun unavailable(walk: WatchWalk): WatchWalkAnswer =
        WatchWalkAnswer.Unavailable(walk.id, WatchWalkCodec.digest(WatchWalkCodec.encode(walk)))

    /** Thousands of fixes whose figures do not repeat, so the walk is several chunks even gzipped. */
    private fun longWalk(): WatchWalk {
        val random = Random(SEED)
        val start = WatchWalkFixtures.START_MILLIS
        val points = (0 until LONG_WALK_POINTS).map { index ->
            RecordingPoint(
                latitude = 47.0 + index * 9.0 / WatchWalkFixtures.METERS_PER_DEGREE + random.nextDouble() * 1e-6,
                longitude = 19.0 + random.nextDouble() * 1e-6,
                timestampEpochMillis = start + (index + 1) * 5_000L,
                horizontalAccuracyMeters = 3.0 + random.nextDouble(),
                elevationMeters = 500.0 + random.nextDouble() * 10.0
            )
        }
        return WatchWalk("long-walk", start, start + (LONG_WALK_POINTS + 1) * 5_000L, null, points)
    }

    private companion object {
        const val PHONE = "phone-node"
        const val WATCH_VERSION = 3L
        const val LONG_WALK_POINTS = 6_000
        const val SEED = 93L

        /** How long the watch waits for an answer before it counts a message lost, and a moment. */
        const val ANSWER_WAIT_MILLIS = 21_000L

        /** More attempts than any test's walks could have between them. */
        const val MAX_ATTEMPTS_IN_A_TEST = 3 * WatchWalkBackgroundRetry.MAX_ATTEMPTS
    }
}
