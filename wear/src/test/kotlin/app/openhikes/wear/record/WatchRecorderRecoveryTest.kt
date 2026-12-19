package app.openhikes.wear.record

import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchRecordingSession
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderRecoveryTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()
    private val service = FakeRecordingServiceStarter()
    private lateinit var sender: WatchWalkSender

    private fun TestScope.recorder(load: Boolean = true, walkLink: WearableMessageLink = link): WatchRecorder {
        val io = UnconfinedTestDispatcher(testScheduler)
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        sender = WatchWalkSender(walkLink, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, backgroundScope)
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        val follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start() = Unit

                override fun stop() = Unit
            },
            clock = clock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = service,
            phone = phone,
            follow = follow,
            sender = sender,
            units = { DistanceUnit.METRIC },
            clock = clock,
            ioDispatcher = io,
            scope = backgroundScope
        ).also {
            if (load) {
                it.load()
                runCurrent()
            }
        }
    }

    private fun TestScope.walk(seconds: Long, metersNorth: Double) {
        clock.advanceBy(Duration.ofSeconds(seconds))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), metersNorth))
        runCurrent()
    }

    @Test
    fun aCoveringQueuedWalkWithExtraFixesDropsTheJournalWithoutOfferingItAgain() = runTest {
        interruptedJournal()
        val session = checkNotNull(WatchRecordingSession.replay(journal.entries))
        val extraPoint = checkNotNull(session.admit(fixAt(START_MILLIS + 20_000L, 30.0), START_MILLIS + 20_000L))
        session.apply(WatchJournalEntry.Point(extraPoint))
        val covering = session.finish(START_MILLIS + 25_000L)
        outbox.put(covering)

        val recorder = recorder()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(outbox.walk(covering.id)).isEqualTo(covering)
    }

    @Test
    fun unreadableOutboxBytesUnderTheSameIdKeepTheJournalAndSaveRepairsThem() = runTest {
        interruptedJournal()
        val expected = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        outbox.putRaw("walk-1", START_MILLIS, "not-gzip".encodeToByteArray())
        val phone = StoringPhone()
        val recorder = recorder(load = false, walkLink = phone)

        // Launch racing a send must not offer the corrupt entry or drop the journal.
        sender.send()
        recorder.load()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        // Another process restart still offers the walk rather than losing it.
        val relaunched = recorder(walkLink = phone)
        assertThat(relaunched.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()

        relaunched.saveInterrupted()
        runCurrent()

        assertThat(relaunched.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(phone.storedWalks["walk-1"]).isEqualTo(expected)
    }

    @Test
    fun aShorterQueuedWalkUnderTheSameIdIsNotEnoughToDropTheJournalAndSaveReplacesIt() = runTest {
        interruptedJournal()
        val full = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val shorter = full.copy(
            endedAtEpochMillis = full.points[1].timestampEpochMillis,
            points = full.points.take(2)
        )
        outbox.put(shorter)
        val phone = StoringPhone()
        val recorder = recorder(load = false, walkLink = phone)

        sender.send()
        recorder.load()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        recorder.saveInterrupted()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(phone.storedWalks["walk-1"]?.points).hasSize(3)
    }

    @Test
    fun continuingOverAShorterQueuedWalkReplacesItWithTheCompleteLine() = runTest {
        interruptedJournal()
        val full = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val shorter = full.copy(
            endedAtEpochMillis = full.points[1].timestampEpochMillis,
            points = full.points.take(2)
        )
        outbox.put(shorter)
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)

        recorder.continueInterrupted()
        runCurrent()
        walk(5, 30.0)
        walk(5, 40.0)
        recorder.stop()
        runCurrent()

        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(phone.storedWalks["walk-1"]?.points).hasSize(5)
    }

    @Test
    fun wrongIdInOutboxContentsKeepsTheJournalAndSaveProtectsBothWalks() = runTest {
        interruptedJournal()
        val expected = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val misfiled = WatchRecordingFixtures.walk(id = "other-walk", points = 4)
        outbox.putRaw("walk-1", START_MILLIS, WatchWalkCodec.encode(misfiled))
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()

        recorder.saveInterrupted()
        runCurrent()

        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("other-walk", "walk-1")
        assertThat(phone.storedWalks["other-walk"]).isEqualTo(misfiled)
        assertThat(phone.storedWalks["walk-1"]).isEqualTo(expected)
    }

    @Test
    fun aDivergentQueuedTrackKeepsBothVersionsAndARestartBeforeJournalRemovalDoesNotDuplicate() = runTest {
        interruptedJournal()
        val journalWalk = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val divergent = journalWalk.copy(
            points = journalWalk.points.dropLast(1) + journalWalk.points.last().copy(longitude = 19.001)
        )
        outbox.put(divergent)
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        // Save writes the divergent copy under a derived id, but the process dies before journal.remove().
        journal.failRemove = true
        recorder.saveInterrupted()
        runCurrent()

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(kept.walkId).isNotEqualTo("walk-1")
        assertThat(journal.bytes).isNotNull()
        assertThat(outbox.walkIds).contains(kept.walkId)

        // On the next launch, the derived id covers the journal, so the journal is dropped without a duplicate.
        journal.failRemove = false
        val relaunched = recorder(walkLink = phone)
        sender.send()
        runCurrent()

        assertThat(relaunched.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("walk-1", kept.walkId)
        assertThat(phone.storedWalks["walk-1"]).isEqualTo(divergent)
        assertThat(phone.storedWalks[kept.walkId]?.points).isEqualTo(journalWalk.points)
    }

    @Test
    fun aStorageFailureOnRepairKeepsTheJournalAndRetrySaveCompletesIt() = runTest {
        interruptedJournal()
        outbox.putRaw("walk-1", START_MILLIS, "corrupt".encodeToByteArray())
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)

        outbox.failWrites = true
        recorder.saveInterrupted()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Unsaved::class.java)
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        outbox.failWrites = false
        recorder.retrySave()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(phone.storedWalks["walk-1"]?.points).hasSize(3)
    }

    @Test
    fun aTemporaryOutboxListingOrReadErrorHoldsTheJournalAndQueueUntilRetryRead() = runTest {
        interruptedJournal()
        val kept = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        outbox.put(kept)
        outbox.failListing = true
        val phone = StoringPhone()
        val recorder = recorder(load = false, walkLink = phone)

        sender.send()
        recorder.load()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable())
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        outbox.failListing = false
        outbox.failReads = true
        recorder.retryRead()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable())
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        outbox.failReads = false
        recorder.retryRead()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly(kept.id)
    }

    private inner class StoringPhone : WearableMessageLink {
        val offered = mutableListOf<String>()
        val stored = mutableListOf<String>()
        val storedWalks = mutableMapOf<String, WatchWalk>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (capability == WatchLinkPaths.PHONE_CAPABILITY) listOf("phone") else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            val offer = WatchWalkTransferCodec.decodeOffer(payload) ?: return true
            offered += offer.walkId
            stored += offer.walkId
            outbox.walk(offer.walkId)?.let { storedWalks[offer.walkId] = it }
            val answer = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
            sender.receive(
                WearableMessage(nodeId, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
            )
            return true
        }
    }

    private fun interruptedJournal() {
        val began = WatchJournalEntry.Began("walk-1", START_MILLIS, null)
        val session = WatchRecordingSession.begin(began)
        var bytes = WatchJournalCodec.encodeLine(began)
        listOf(5_000L to 0.0, 10_000L to 10.0, 15_000L to 20.0).forEach { (at, north) ->
            val point = checkNotNull(session.admit(fixAt(START_MILLIS + at, north), START_MILLIS + at))
            val entry = WatchJournalEntry.Point(point)
            session.apply(entry)
            bytes += WatchJournalCodec.encodeLine(entry)
        }
        journal.bytes = bytes
        clock.set(Instant.ofEpochMilli(START_MILLIS + 20_000L))
    }
}
