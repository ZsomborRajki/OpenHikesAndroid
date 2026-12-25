package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkBackgroundRetry
import app.openhikes.core.model.WatchWalkRetryOutcome
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkRetrySituation
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderBackgroundRetryTest {
    private val fixture = WatchWalkSenderFixture()

    @Test
    fun theAppsProcessStartingIsNotByItselfAnAskSoItSendsNothing() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())

        // WorkManager, the tile, or a push from the phone started the process; the recorder read its
        // journal and let every walk go.
        val sender = fixture.started(this)
        advanceTimeBy(3_600_000L)
        assertThat(fixture.phone.paths).isEmpty()

        sender.send()
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun anAskArmsTheBackgroundRetryBeforeItsFirstMessageAndARoundThatDeliversLetsItGo() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.answers = false
        val sender = fixture.started(this)

        sender.send()
        runCurrent()
        // Armed while the first message waits for its answer: a process ended now is retried too.
        assertThat(fixture.retries.isArmed).isTrue()
        assertThat(fixture.phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)

        fixture.phone.answers = true
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + WatchWalkSenderFixture.ANSWER_WAIT_MILLIS)

        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(fixture.retries.isArmed).isFalse()
    }

    @Test
    fun withNoPhoneInReachNothingIsArmedForItsComingBackStartsARoundOfItsOwn() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.nearby = false
        val sender = fixture.started(this)

        sender.send()
        advanceTimeBy(3_600_000L)
        assertThat(fixture.retries.timesArmed).isEqualTo(0)

        fixture.phone.nearby = true
        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aWalkWhoseSendFailedIsRetriedOnceTheWatchsProcessHasDied() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.unavailable(it) }
        val firstProcess = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        fixture.started(this, scope = firstProcess).send()
        runCurrent()
        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
        assertThat(fixture.retries.isArmed).isTrue()

        // The system ends the process, and its own retries with it; the phone can store again.
        firstProcess.cancel()
        fixture.phone.verdict = null
        val offers = fixture.phone.paths.size
        advanceTimeBy(WatchWalkBackgroundRetry.delayBeforeMillis(1) - 1)
        assertThat(fixture.retries.isDue).isFalse()
        assertThat(fixture.phone.paths).hasSize(offers)

        advanceTimeBy(1)
        assertThat(fixture.retries.isDue).isTrue()
        // WorkManager starts a process for the attempt, which sends nothing until the attempt runs.
        val retrying = fixture.started(this)
        runCurrent()
        assertThat(fixture.phone.paths).hasSize(offers)
        val outcome = fixture.runAttemptFor(retrying)

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(fixture.phone.stored.keys).containsExactly("walk-1")
        assertThat(retrying.waiting.value.storedIds).containsExactly("walk-1")
        assertThat(fixture.retries.isArmed).isFalse()
    }

    @Test
    fun anAttemptAsksAboutRecordingsOnlyOnceAWalkWaitsAndAPhoneIsInReachAndThenSendsNothing() = runTest {
        val sender = fixture.started(this)
        fixture.recording = true

        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.nearby = false
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
        assertThat(fixture.recordingChecks).isEqualTo(0)

        fixture.phone.nearby = true
        val held = sender.retryInBackground()
        assertThat(held).isEqualTo(WatchWalkRetryOutcome(WatchWalkRetrySituation.RECORDING, attemptsLeft = true))
        assertThat(fixture.recordingChecks).isEqualTo(1)
        assertThat(fixture.phone.paths).isEmpty()
        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")

        fixture.recording = false
        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aRecordingStartingDuringPeerDiscoveryHoldsTheNextChunkUntilStop() = runTest {
        val walk = fixture.longWalk()
        fixture.outbox.put(walk)
        val sender = fixture.started(this)
        val discoverPeer = CompletableDeferred<Unit>()
        fixture.phone.beforePeers = {
            if (fixture.phone.paths.lastOrNull() == WatchLinkPaths.WALK_OFFER) discoverPeer.await()
        }

        sender.recordingEnded()
        runCurrent()
        assertThat(fixture.phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)

        fixture.recording = true
        discoverPeer.complete(Unit)
        runCurrent()

        assertThat(fixture.phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(fixture.outbox.walkIds).containsExactly(walk.id)

        fixture.recording = false
        sender.recordingEnded()
        runCurrent()
        assertThat(fixture.phone.stored[walk.id]).isEqualTo(walk)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aWalkTheRecorderHoldsIsNothingToOfferAndGoesOnceTheHoldLetsGo() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        val sender = fixture.started(this)
        sender.hold(WatchQueueHold.Walk("walk-1"))

        assertThat(sender.retryInBackground().situation).isEqualTo(WatchWalkRetrySituation.NOTHING_TO_OFFER)

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun eachVersionOfAWalkGetsFourAttemptsAndAPhoneThatKeepsAskingBuysNoMore() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.unavailable(it) }
        fixture.started(this).send()
        runCurrent()

        val attempts = fixture.runAttemptsWhileArmed(this)
        assertThat(attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(fixture.outbox.retryCount("walk-1")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        // The phone's app keeps dying and starting, asking each time; the watch's process dies too.
        val armed = fixture.retries.timesArmed
        repeat(3) {
            fixture.inANewProcess(this) { sender ->
                sender.receive(
                    WearableMessage(
                        WatchWalkSenderFixture.PHONE,
                        WatchLinkPaths.WALK_REQUEST,
                        WatchWalkTransferCodec.encodeWalkRequest(1L)
                    )
                )
                runCurrent()
            }
        }
        advanceTimeBy(4 * 3_600_000L)
        // Each ask sent the walk, as before, but armed nothing: the version has had its attempts.
        assertThat(fixture.retries.timesArmed).isEqualTo(armed)
        assertThat(fixture.retries.isArmed).isFalse()
        assertThat(fixture.outbox.retryCount("walk-1")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)

        // Nothing is lost: the walk still crosses at the next ask that finds the phone able.
        fixture.phone.verdict = null
        fixture.started(this).send()
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aSecondWalkStoppedDuringTheRetryStartsTheScheduleOverAndGetsItsOwnFourAttempts() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        repeat(2) {
            fixture.advanceUntilDue(this)
            fixture.runAttemptFor(sender)
        }
        assertThat(fixture.outbox.retryCount("first")?.attempts).isEqualTo(2)

        // Stop keeps a second walk and asks; its send fails too, and starts the schedule over.
        fixture.outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        sender.send()
        runCurrent()
        assertThat(fixture.retries.attemptsRun).isEqualTo(0)
        advanceTimeBy(WatchWalkBackgroundRetry.FIRST_DELAY_MILLIS - 1)
        assertThat(fixture.retries.isDue).isFalse()

        // The first has two attempts left, the second four: four more attempts, then the retry ends.
        val more = fixture.runAttemptsWhileArmed(this)
        assertThat(more).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(fixture.outbox.retryCount("first")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(fixture.outbox.retryCount("second")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(fixture.outbox.walkIds).containsExactly("first", "second").inOrder()
    }

    @Test
    fun aWalkWhoseSendFailsWhileTheLastAttemptRunsIsTriedAgainByThatAttemptsSchedule() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        repeat(WatchWalkBackgroundRetry.MAX_ATTEMPTS - 1) {
            fixture.advanceUntilDue(this)
            fixture.runAttemptFor(sender)
        }

        // During the first's last attempt, Stop keeps a second walk and asks: its round arms nothing,
        // since an attempt runs, and the attempt's own outcome carries the schedule on.
        fixture.advanceUntilDue(this)
        val armed = fixture.retries.timesArmed
        var stopped = false
        fixture.phone.beforeOffer = {
            if (!stopped) {
                stopped = true
                fixture.outbox.put(
                    WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L)
                )
                sender.send()
            }
        }
        val last = fixture.runAttemptFor(sender)
        assertThat(fixture.retries.timesArmed).isEqualTo(armed)
        assertThat(fixture.outbox.retryCount("first")?.attempts).isEqualTo(WatchWalkBackgroundRetry.MAX_ATTEMPTS)
        assertThat(last.triesAgain).isTrue()
        assertThat(fixture.retries.isArmed).isTrue()

        fixture.phone.verdict = null
        fixture.advanceUntilDue(this)
        assertThat(fixture.runAttemptFor(sender).situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aRoundLeftToAnAttemptThatEndsTheRetryWithoutReadingItsWalkIsArmedAsTheAttemptEnds() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        fixture.advanceUntilDue(this)

        // While the attempt asks whether the phone is in reach, Stop keeps a second walk and asks:
        // its round finds the phone, leaves the schedule to the attempt, and fails. The phone is
        // gone by the time the attempt hears back, so the attempt ends the retry without reading
        // that round's walk; it arms the schedule the round left to it.
        var stopped = false
        fixture.phone.beforePeers = {
            if (!stopped) {
                stopped = true
                fixture.outbox.put(
                    WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L)
                )
                sender.send()
                runCurrent()
                fixture.phone.nearby = false
            }
        }
        val outcome = fixture.runAttemptFor(sender)

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.PHONE_OUT_OF_REACH)
        assertThat(fixture.phone.paths).contains(WatchLinkPaths.WALK_OFFER)
        assertThat(fixture.retries.isArmed).isTrue()
        assertThat(fixture.outbox.walkIds).containsExactly("first", "second").inOrder()
    }

    @Test
    fun aRoundThatDeliversWhileAnAttemptRunsLeavesTheRetryToTheAttemptsOwnOutcome() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        fixture.phone.verdict = null
        val disarms = fixture.retries.disarms

        // An ask arrives while the attempt runs: its round delivers, and lets go of nothing.
        fixture.phone.beforeOffer = { sender.send() }
        val outcome = sender.retryInBackground()

        assertThat(outcome.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(outcome.triesAgain).isFalse()
        assertThat(fixture.retries.disarms).isEqualTo(disarms)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aRecordingThatStartsAfterAFailedAttemptHoldsBackTheProcesssOwnRetryUntilItEnds() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)
        assertThat(fixture.runAttemptFor(sender).situation).isEqualTo(WatchWalkRetrySituation.LEFT_UNSENT)
        val offers = fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }

        // The attempt left the process's own retry behind; a recording starts before it comes due.
        fixture.recording = true
        fixture.phone.verdict = null
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + WatchWalkRetryPolicy.delayMillis(2) + 1_000L)
        assertThat(fixture.recordingChecks).isAtLeast(2)
        assertThat(fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(offers)

        // The recording ends; the process's next retry sends, with nobody asking.
        fixture.recording = false
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(3))
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneComingBackInReachDuringARecordingSendsNothingAndTheRetryDeliversAfterIt() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.recording = true
        val process = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val sender = fixture.started(this, scope = process)

        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()
        assertThat(fixture.phone.paths).isEmpty()
        // Armed all the same: the walk waits for the phone, which is in reach.
        assertThat(fixture.retries.isArmed).isTrue()

        // The process dies. The first attempt, in a process of its own, still finds the recording; a
        // later one, once the recording has ended, delivers with nobody asking.
        process.cancel()
        fixture.advanceUntilDue(this)
        val held = fixture.inANewProcess(this) { fixture.runAttemptFor(it) }
        assertThat(held.situation).isEqualTo(WatchWalkRetrySituation.RECORDING)
        assertThat(fixture.phone.paths).isEmpty()
        fixture.recording = false
        fixture.advanceUntilDue(this)
        val delivered = fixture.inANewProcess(this) { fixture.runAttemptFor(it) }
        assertThat(delivered.situation).isEqualTo(WatchWalkRetrySituation.DELIVERED)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aRecordingThatStartsMidRoundStopsAnUnaskedRoundBeforeItsNextMessage() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        val sender = fixture.started(this)
        fixture.phone.afterStored = { fixture.recording = true }

        val outcome = sender.retryInBackground()

        assertThat(outcome).isEqualTo(WatchWalkRetryOutcome(WatchWalkRetrySituation.RECORDING, attemptsLeft = true))
        assertThat(fixture.phone.stored.keys).containsExactly("first")
        assertThat(fixture.outbox.walkIds).containsExactly("second")
    }

    @Test
    fun anAskDuringARecordingSendsAsItAlwaysHas() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.recording = true
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(fixture.recordingChecks).isEqualTo(0)
    }
}
