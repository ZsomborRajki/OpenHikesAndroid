package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalk
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** What is told of the phone's answers once the recorder keeps another version of a walk. */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchWalkSenderKeptTest {
    private val fixture = WatchWalkSenderFixture()
    private val longer = WatchWalkFixtures.walk(points = 6)
    private val shorter = longer.copy(
        endedAtEpochMillis = longer.points[3].timestampEpochMillis,
        points = longer.points.take(4)
    )
    private val other = WatchWalkFixtures.walk(id = "other", startedAt = WatchWalkFixtures.START_MILLIS + 60_000L)

    /** A sender whose phone refused each of [walks]; its reads of the disk take their turn. */
    private fun TestScope.refusing(vararg walks: WatchWalk): WatchWalkSender {
        walks.forEach(fixture.outbox::put)
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this, ioDispatcher = StandardTestDispatcher(testScheduler))
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactlyElementsIn(walks.map { it.id })
        return sender
    }

    /** A read by [sender] that has the walks as they are now, and tells of them only once released. */
    private fun TestScope.startedReading(sender: WatchWalkSender): HeldDispatcher {
        val held = HeldDispatcher()
        backgroundScope.launch(held) { sender.reload() }
        held.hold()
        runCurrent()
        return held
    }

    @Test
    fun aRefusalEndsWithTheVersionItWasOfThoughTheListCannotBeRead() = runTest {
        val sender = refusing(shorter, other)
        fixture.outbox.put(longer)
        fixture.outbox.failListing = true

        sender.kept(longer.id)

        assertThat(sender.waiting.value.rejectedIds).containsExactly("other")
        assertThat(sender.waiting.value.waitingIds).containsExactly("walk-1", "other").inOrder()

        // The new version goes across once the list reads again, and the refused one still waits.
        fixture.outbox.failListing = false
        fixture.phone.verdict = null
        sender.send()
        runCurrent()
        assertThat(fixture.phone.stored).containsExactly("walk-1", longer)
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).containsExactly("other")
    }

    /** A longer copy of another walk was misfiled under the kept walk's id, and the Save moved it home. */
    @Test
    fun aRefusalOfAnotherWalkThatTheSamePutReplacedEndsToo() = runTest {
        val sender = refusing(shorter)
        val kept = WatchWalkFixtures.walk(id = "kept")
        fixture.outbox.putRaw(kept.id, longer.startedAtEpochMillis, WatchWalkCodec.encode(longer))
        fixture.outbox.put(kept)
        assertThat(fixture.outbox.walk(longer.id)).isEqualTo(longer)
        fixture.outbox.failListing = true

        sender.kept(kept.id)

        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aRefusalOfTheVersionStillHereStands() = runTest {
        val sender = refusing(longer)
        // The walk already waiting covers this one, and stays as it is.
        assertThat(fixture.outbox.put(shorter)).isEqualTo(longer.id)
        fixture.outbox.failListing = true

        sender.kept(longer.id)

        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")
    }

    @Test
    fun aRefusalThatCannotBeCheckedIsToldAgainOnceTheListReads() = runTest {
        val sender = refusing(longer, other)
        fixture.outbox.failReads = true

        sender.kept(longer.id)
        assertThat(sender.waiting.value.rejectedIds).containsExactly("other")

        fixture.outbox.failReads = false
        sender.reload()
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1", "other")
    }

    @Test
    fun aDiscardThatFailedIsNotToldOfTheVersionThatTookTheWalksPlace() = runTest {
        val sender = refusing(shorter, other)
        fixture.outbox.failRemovals = true
        sender.discardRejected(shorter.id, sender.waiting.value.rejectedVersions.getValue(shorter.id))
        runCurrent()
        assertThat(sender.waiting.value.discardFailedWalkId).isEqualTo("walk-1")
        fixture.outbox.put(longer)
        fixture.outbox.failListing = true

        sender.kept(longer.id)

        assertThat(sender.waiting.value.discardFailed).isFalse()
        assertThat(sender.waiting.value.discardFailedWalkId).isNull()
    }

    @Test
    fun aReadBegunBeforeTheSaveDoesNotBringTheRefusalBackAsItEnds() = runTest {
        val sender = refusing(shorter)
        val slow = startedReading(sender)
        fixture.outbox.put(longer)

        backgroundScope.launch {
            sender.kept(longer.id)
            sender.reload()
        }
        runCurrent()
        slow.release()
        runCurrent()

        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    /** The old read ends, at the latest, just as the round has found the phone and is about to send. */
    @Test
    fun theNewVersionIsSentThoughAReadBegunBeforeTheSaveEndsMeanwhile() = runTest {
        val sender = refusing(shorter)
        val slow = startedReading(sender)
        fixture.outbox.put(longer)
        fixture.phone.verdict = null
        fixture.phone.beforePeers = { slow.release() }

        backgroundScope.launch {
            sender.kept(longer.id)
            sender.reload()
            sender.send()
        }
        runCurrent()
        slow.release()
        runCurrent()

        assertThat(fixture.phone.stored).containsExactly("walk-1", longer)
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
        assertThat(sender.waiting.value.rejectedIds).isEmpty()
    }

    @Test
    fun aStoredFileThatCannotBeDeletedIsNotWaitingButItsReplacementIs() = runTest {
        fixture.outbox.put(shorter)
        fixture.outbox.failRemovals = true
        val sender = fixture.started(this)
        sender.send()
        runCurrent()

        assertThat(sender.waiting.value.waitingIds).isEmpty()
        assertThat(fixture.outbox.walk(shorter.id)).isEqualTo(shorter)
        fixture.outbox.put(longer)
        sender.reload()
        assertThat(sender.waiting.value.storedIds).isEmpty()
        assertThat(sender.waiting.value.waitingIds).containsExactly(longer.id)
    }

    @Test
    fun aVersionKeptAfterThePhoneStoredAnEarlierOneIsNotCalledStored() = runTest {
        fixture.outbox.put(shorter)
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
        fixture.outbox.put(longer)
        fixture.outbox.failListing = true

        sender.kept(longer.id)

        assertThat(sender.waiting.value.storedIds).isEmpty()
    }

    /** Runs what it is given at once, and from [hold] on only when it is [release]d. */
    private class HeldDispatcher : CoroutineDispatcher() {
        private val held = mutableListOf<Runnable>()
        private var isHolding = false

        fun hold() {
            isHolding = true
        }

        fun release() {
            isHolding = false
            val due = held.toList()
            held.clear()
            due.forEach(Runnable::run)
        }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (isHolding) held += block else block.run()
        }
    }
}
