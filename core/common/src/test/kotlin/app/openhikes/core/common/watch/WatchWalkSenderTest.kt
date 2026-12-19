package app.openhikes.core.common.watch

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkBackgroundRetry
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

    /**
     * The phone's side of the transfer, kept as small as the protocol allows: chunks in order, the
     * digest checked, and an answer for each message unless told to stay silent.
     */
    private inner class PhoneDouble : WearableMessageLink {
        var nearby = true
        var answers = true
        var verdict: ((WatchWalk) -> WatchWalkAnswer?)? = null
        val stored = mutableMapOf<String, WatchWalk>()
        val received = mutableMapOf<String, ByteArray>()
        val paths = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (nearby && capability == WatchLinkPaths.PHONE_CAPABILITY) listOf(PHONE) else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            if (!nearby) return false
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
                WatchLinkPaths.WALK_CHUNK -> WatchWalkTransferCodec.decodeChunk(payload)?.let { chunk ->
                    val so = (received[chunk.walkId] ?: ByteArray(0)) + chunk.bytes
                    received[chunk.walkId] = so
                    if (so.size < chunk.byteCount) {
                        WatchWalkAnswer.Next(chunk.walkId, chunk.digest, chunk.index + 1)
                    } else {
                        check(WatchWalkCodec.digest(so) == chunk.digest)
                        val walk = checkNotNull(WatchWalkCodec.decode(so))
                        // Like the phone, which lets go of what it staged once it answers.
                        received.remove(walk.id)
                        verdict?.invoke(walk) ?: WatchWalkAnswer.Stored(walk.id, chunk.digest).also {
                            stored[walk.id] = walk
                        }
                    }
                }
                else -> null
            }
            if (answers && answer != null) {
                sender.receive(
                    WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                )
            }
            return true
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
        assertThat(retries.timesArmed).isEqualTo(1)
    }

    @Test
    fun withNoPhoneInReachNothingIsArmedForItsComingBackIsAnAskOfItsOwn() = runTest {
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
        val situation = retrying.retryInBackground { false }
        retries.attempted(WatchWalkBackgroundRetry.triesAgain(1, situation))

        assertThat(situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
        assertThat(phone.stored.keys).containsExactly("walk-1")
        assertThat(retries.isArmed).isFalse()
    }

    @Test
    fun anAttemptAsksAboutRecordingsOnlyOnceAWalkWaitsAndAPhoneIsInReachAndThenSendsNothing() = runTest {
        val sender = started()
        var asked = 0
        val recording: suspend () -> Boolean = {
            asked += 1
            true
        }

        assertThat(sender.retryInBackground(recording)).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)
        outbox.put(WatchWalkFixtures.walk())
        phone.nearby = false
        assertThat(sender.retryInBackground(recording)).isEqualTo(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
        assertThat(asked).isEqualTo(0)

        phone.nearby = true
        assertThat(sender.retryInBackground(recording)).isEqualTo(WatchWalkRetrySituation.RECORDING)
        runCurrent()
        assertThat(asked).isEqualTo(1)
        assertThat(phone.paths).isEmpty()
        assertThat(outbox.walkIds).containsExactly("walk-1")

        assertThat(sender.retryInBackground { false }).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aWalkTheRecorderHoldsIsNothingToOfferAndGoesOnceTheHoldLetsGo() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        val sender = started()
        sender.hold(WatchQueueHold.Walk("walk-1"))

        assertThat(sender.retryInBackground { false }).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun theAttemptsAreBoundedAndNeitherTheyNorTheProcesssOwnRetriesArmAnother() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()

        var attempt = 0
        while (retries.isArmed) {
            attempt += 1
            val situation = sender.retryInBackground { false }
            assertThat(situation).isEqualTo(WatchWalkRetrySituation.LEFT_UNSENT)
            retries.attempted(WatchWalkBackgroundRetry.triesAgain(attempt, situation))
        }
        assertThat(retries.attemptsRun).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        // The process lives on, and its own retries with it: they arm nothing, and nothing is lost.
        advanceTimeBy(4 * 3_600_000L)
        assertThat(retries.timesArmed).isEqualTo(1)
        assertThat(outbox.walkIds).containsExactly("walk-1")

        // The next ask buys attempts of its own.
        sender.send()
        runCurrent()
        assertThat(retries.timesArmed).isEqualTo(2)
    }

    @Test
    fun aRoundThatDeliversWhileAnAttemptRunsLeavesTheRetryToTheAttemptsOwnOutcome() = runTest {
        outbox.put(WatchWalkFixtures.walk())
        phone.verdict = { unavailable(it) }
        val sender = started()
        sender.send()
        runCurrent()
        phone.verdict = null

        val situation = sender.retryInBackground {
            // An ask arrives while the attempt checks: its round delivers, and lets go of nothing.
            sender.send()
            false
        }

        assertThat(situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(retries.disarms).isEqualTo(0)
        assertThat(outbox.walkIds).isEmpty()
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
    }
}
