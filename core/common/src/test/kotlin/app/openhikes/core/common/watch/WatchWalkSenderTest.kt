package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchQueueHold
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderTest {
    private val fixture = WatchWalkSenderFixture()

    @Test
    fun aKeptWalkCrossesAndIsLetGoOnlyOnceThePhoneStoredIt() = runTest {
        val walk = fixture.longWalk()
        fixture.outbox.put(walk)
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(fixture.phone.paths.count { it == WatchLinkPaths.WALK_CHUNK }).isAtLeast(2)
        assertThat(fixture.phone.stored[walk.id]).isEqualTo(walk)
        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(sender.waiting.value.waitingIds).isEmpty()
        assertThat(sender.waiting.value.storedIds).containsExactly(walk.id)
    }

    @Test
    fun aWalkIsCalledStoredFromThePhonesAnswerThoughTheListCannotBeReadAfterIt() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.afterStored = { fixture.outbox.failListing = true }
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
    }

    @Test
    fun aStoredWalkTheWatchCannotDeleteYetIsStillCalledStored() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.outbox.failRemovals = true
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(sender.waiting.value.waitingIds).isEmpty()
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
    }

    @Test
    fun onlyTheWalkThePhoneStoredIsCalledStoredWhileTheNextOneWaits() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        fixture.phone.verdict = { walk -> if (walk.id == "second") fixture.unavailable(walk) else null }
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(sender.waiting.value.waitingIds).containsExactly("second")
        assertThat(sender.waiting.value.storedIds).containsExactly("first")
    }

    @Test
    fun walksGoOldestFirst() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "later", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        fixture.outbox.put(WatchWalkFixtures.walk(id = "earlier"))
        val order = mutableListOf<String>()
        fixture.phone.verdict = { walk ->
            order += walk.id
            null
        }

        fixture.started(this).send()
        runCurrent()

        assertThat(order).containsExactly("earlier", "later").inOrder()
    }

    @Test
    fun withNoPhoneInReachTheWalkWaitsAndIsTriedAgainAfterAMinute() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.nearby = false
        val sender = fixture.started(this)

        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.waitingIds).containsExactly("walk-1")

        fixture.phone.nearby = true
        advanceTimeBy(59_000L)
        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
        advanceTimeBy(2_000L)

        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun anAnswerLostOnTheWayKeepsTheWalkForTheNextRound() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.answers = false
        val sender = fixture.started(this)

        sender.send()
        advanceTimeBy(30_000L)
        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.storedIds).isEmpty()

        fixture.phone.answers = true
        advanceTimeBy(60_000L)

        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(fixture.phone.stored).containsKey("walk-1")
    }

    @Test
    fun aPhoneThatCannotStoreNowKeepsTheWalkOnTheWatch() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.unavailable(it) }
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aRejectedWalkIsKeptShownAndNotSentAgainEvenAfterTheWatchAppRestarts() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        val offers = fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }

        sender.send()
        advanceTimeBy(3_600_000L)
        // The watch app's process dies; the next one starts a round as the app starts.
        val restarted = fixture.started(this)
        restarted.send()
        advanceTimeBy(3_600_000L)

        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
        assertThat(restarted.waiting.value.rejectedIds).containsExactly("walk-1")
        assertThat(fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(offers)
    }

    @Test
    fun aRejectedWalkIsOfferedAgainOnceThePhonesAppOrTheWatchsAppChanged() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        // The same phone app asks for walks: nothing changed, nothing is sent.
        sender.receive(walkRequest(phoneVersion = 7L))
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")

        // An updated phone app asks: the walk is offered, and this phone takes it.
        fixture.phone.verdict = null
        sender.receive(walkRequest(phoneVersion = 8L))
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()

        // And a watch app updated since a rejection offers the walk again by itself.
        fixture.outbox.put(WatchWalkFixtures.walk(id = "walk-2"))
        fixture.phone.verdict = { fixture.rejected(it, 8L) }
        sender.send()
        runCurrent()
        fixture.phone.verdict = null
        fixture.started(this, watchVersion = WatchWalkSenderFixture.WATCH_VERSION + 1).send()
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun aPreviousWatchVersionCannotHideANewPhoneRefusalWhenStorageIsFull() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        fixture.started(this).send()
        runCurrent()
        fixture.outbox.failWrites = true
        val updated = fixture.started(this, watchVersion = WatchWalkSenderFixture.WATCH_VERSION + 1)
        updated.send()
        runCurrent()

        assertThat(fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(2)
        val version = updated.waiting.value.rejectedVersions.getValue("walk-1")
        val repair = WatchWalkFixtures.walk(points = 5)
        fixture.outbox.putRaw(repair.id, repair.startedAtEpochMillis, WatchWalkCodec.encode(repair))
        updated.discardRejected(repair.id, version).join()
        assertThat(fixture.outbox.walk(repair.id)).isEqualTo(repair)
        assertThat(updated.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aRejectionThatCouldNotBeWrittenDownStandsUntilThePhonesAppChanged() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.outbox.failWrites = true
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")
        val offers = fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }

        // The same phone app is opened again, and would not answer an offer this time.
        fixture.phone.answers = false
        sender.receive(walkRequest(phoneVersion = 7L))
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")
        assertThat(fixture.phone.paths.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(offers)

        fixture.phone.answers = true
        fixture.phone.verdict = null
        sender.receive(walkRequest(phoneVersion = 8L))
        runCurrent()
        assertThat(fixture.phone.stored.keys).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun tryAgainLetsGoOfARejectionThatCouldNotBeWrittenDown() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.outbox.failWrites = true
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")

        fixture.phone.verdict = null
        sender.retryRejected()
        runCurrent()

        assertThat(fixture.phone.stored.keys).containsExactly("walk-1")
    }

    @Test
    fun theHikerCanTryARejectedWalkAgainOrDiscardIt() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "first"))
        fixture.outbox.put(WatchWalkFixtures.walk(id = "second", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("first", "second")

        sender.discardRejected("first", sender.waiting.value.rejectedVersions.getValue("first"))
        runCurrent()
        assertThat(fixture.outbox.walkIds).containsExactly("second")
        assertThat(sender.waiting.value.storedIds).isEmpty()

        fixture.phone.verdict = null
        sender.retryRejected()
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(sender.waiting.value.storedIds).containsExactly("second")
        assertThat(fixture.phone.stored.keys).containsExactly("second")
    }

    @Test
    fun discardingAnOldRejectionKeepsTheReplacementWalk() = runTest {
        val walk = WatchWalkFixtures.walk()
        fixture.outbox.put(walk)
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactly(walk.id)

        val replacement = walk.copy(
            endedAtEpochMillis = walk.endedAtEpochMillis + 1_000L,
            points = walk.points + walk.points.last().copy(timestampEpochMillis = walk.endedAtEpochMillis + 1_000L)
        )
        fixture.outbox.put(replacement)
        sender.discardRejected(walk.id, sender.waiting.value.rejectedVersions.getValue(walk.id))
        runCurrent()

        assertThat(fixture.outbox.walk(walk.id)).isEqualTo(replacement)
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun onlyAWalkThePhoneRejectedCanBeDiscardedFromHere() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.nearby = false
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        sender.discardRejected("walk-1", fixture.outbox.readForTransfer("walk-1")!!.version)
        runCurrent()

        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun aWalkThePhoneAlreadyHasIsLetGoWithoutSendingItAgain() = runTest {
        val walk = WatchWalkFixtures.walk()
        fixture.phone.stored[walk.id] = walk
        fixture.outbox.put(walk)

        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        assertThat(fixture.phone.paths).containsExactly(WatchLinkPaths.WALK_OFFER)
        assertThat(fixture.outbox.walkIds).isEmpty()
        assertThat(sender.waiting.value.storedIds).containsExactly(walk.id)
    }

    @Test
    fun thePhoneAskingForWalksStartsARound() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        val sender = fixture.started(this)

        sender.receive(
            WearableMessage(
                WatchWalkSenderFixture.PHONE,
                WatchLinkPaths.WALK_REQUEST,
                WatchWalkTransferCodec.encodeWalkRequest(1L)
            )
        )
        runCurrent()

        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneComingBackInReachStartsARound() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        val sender = fixture.started(this)

        sender.peerReachabilityChanged(WatchLinkPaths.PHONE_CAPABILITY, isNearbyReachable = true)
        runCurrent()

        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun anAnswerForAnotherWalkIsNotTakenForThisOne() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        fixture.phone.answers = false
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        sender.receive(
            WearableMessage(
                WatchWalkSenderFixture.PHONE,
                WatchLinkPaths.WALK_ANSWER,
                WatchWalkTransferCodec.encodeAnswer(WatchWalkAnswer.Stored("walk-2", "a".repeat(64)))
            )
        )
        advanceTimeBy(25_000L)

        assertThat(fixture.outbox.walkIds).containsExactly("walk-1")
    }

    @Test
    fun nothingGoesUntilTheRecorderHasReadItsJournalAndThenARoundRunsByItself() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk())
        val sender = WatchWalkSender(
            fixture.phone,
            fixture.outbox,
            fixture.retryScheduler(this),
            fixture.recordingCheck,
            WatchWalkSenderFixture.WATCH_VERSION,
            UnconfinedTestDispatcher(testScheduler),
            backgroundScope
        )
        fixture.sender = sender

        sender.send()
        runCurrent()
        assertThat(fixture.phone.paths).isEmpty()

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun theWalkTheRecorderHoldsIsNeverOfferedAndTheOthersAre() = runTest {
        fixture.outbox.put(WatchWalkFixtures.walk(id = "held"))
        fixture.outbox.put(WatchWalkFixtures.walk(id = "other", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L))
        val sender = fixture.started(this)
        sender.hold(WatchQueueHold.Walk("held"))

        sender.send()
        advanceTimeBy(3_600_000L)

        assertThat(fixture.outbox.walkIds).containsExactly("held")
        assertThat(fixture.phone.stored.keys).containsExactly("other")

        sender.hold(WatchQueueHold.None)
        runCurrent()
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    @Test
    fun thePhoneStoringOneVersionNeverDeletesTheLongerOneASavePutInItsPlaceMeanwhile() = runTest {
        val longer = WatchWalkFixtures.walk(id = "walk-b", points = 6)
        val shorter = longer.copy(
            endedAtEpochMillis = longer.points[3].timestampEpochMillis,
            points = longer.points.take(4)
        )
        fixture.outbox.put(shorter)
        // The phone has stored the shorter version, and its answer is on the way when a Save repairs it.
        fixture.phone.afterStored = {
            fixture.phone.afterStored = {}
            assertThat(fixture.outbox.put(longer)).isEqualTo("walk-b")
        }
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(fixture.phone.stored["walk-b"]).isEqualTo(shorter)
        assertThat(fixture.outbox.walk("walk-b")).isEqualTo(longer)
        assertThat(sender.waiting.value.waitingIds).containsExactly("walk-b")
        assertThat(sender.waiting.value.storedIds).isEmpty()
    }

    @Test
    fun anOutboxThatCannotBeListedIsNotTakenForAnEmptyOneAndIsTriedAgain() = runTest {
        val walk = WatchWalkFixtures.walk()
        fixture.outbox.put(walk)
        fixture.outbox.failListing = true
        val sender = fixture.started(this)

        sender.send()
        runCurrent()

        assertThat(fixture.phone.stored).isEmpty()
        assertThat(sender.waiting.value.isLoaded).isFalse()

        fixture.outbox.failListing = false
        advanceTimeBy(WatchWalkRetryPolicy.delayMillis(1) + 1)
        runCurrent()

        assertThat(fixture.phone.stored).containsExactly(walk.id, walk)
        assertThat(fixture.outbox.walkIds).isEmpty()
    }

    /** The phone's app, at [phoneVersion], asks for the waiting walks as it starts. */
    private fun walkRequest(phoneVersion: Long) = WearableMessage(
        WatchWalkSenderFixture.PHONE,
        WatchLinkPaths.WALK_REQUEST,
        WatchWalkTransferCodec.encodeWalkRequest(phoneVersion)
    )
}
