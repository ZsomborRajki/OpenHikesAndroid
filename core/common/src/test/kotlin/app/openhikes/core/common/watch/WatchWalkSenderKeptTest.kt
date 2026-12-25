package app.openhikes.core.common.watch

import app.openhikes.core.model.WatchWalk
import app.openhikes.core.testing.WatchWalkFixtures
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    /** A sender whose phone refused each of [walks]. */
    private fun TestScope.refusing(vararg walks: WatchWalk): WatchWalkSender {
        walks.forEach(fixture.outbox::put)
        fixture.phone.verdict = { fixture.rejected(it, 7L) }
        val sender = fixture.started(this)
        sender.send()
        runCurrent()
        assertThat(sender.waiting.value.rejectedIds).containsExactlyElementsIn(walks.map { it.id })
        return sender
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
        sender.discardRejected(shorter.id)
        runCurrent()
        assertThat(sender.waiting.value.discardFailedWalkId).isEqualTo("walk-1")
        fixture.outbox.put(longer)
        fixture.outbox.failListing = true

        sender.kept(longer.id)

        assertThat(sender.waiting.value.discardFailed).isFalse()
        assertThat(sender.waiting.value.discardFailedWalkId).isNull()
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
}
