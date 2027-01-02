package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkCodec
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchRecordingSession
import app.openhikes.core.model.WatchWalk
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.model.WatchWalkRejection
import app.openhikes.core.model.WatchWalkRetryPolicy
import app.openhikes.core.model.WatchWalkTransfer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures.START_MILLIS
import app.openhikes.wear.record.WatchRecordingFixtures.fixAt
import app.openhikes.wear.surfaces.FakeInterruptedHikeSurface
import app.openhikes.wear.surfaces.OngoingRecordingSurface
import app.openhikes.wear.surfaces.WatchSurfacesSync
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.WatchTrailRepository
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        sender = WatchWalkSender(walkLink, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, backgroundScope)
        val trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        val follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = backgroundScope
        )
        return WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = service,
            tapper = {},
            phone = phone,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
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
    fun savingAnotherWalkDoesNotReadKnownOversizedDamageAgain() = runTest {
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)
        outbox.putRaw("damaged", START_MILLIS - 1L, ByteArray(WatchWalkTransfer.MAX_WALK_BYTES + 1))
        var reads = 0
        outbox.onRead = { if (it == "damaged") reads += 1 }
        sender.reload()
        assertThat(reads).isEqualTo(1)

        recorder.start()
        runCurrent()
        walk(5, 0.0)
        walk(5, 10.0)
        recorder.stop()
        runCurrent()

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(phone.stored).containsExactly(kept.walkId)
        assertThat(sender.waiting.value.unsendableIds).containsExactly("damaged")
        assertThat(reads).isEqualTo(1)
    }

    @Test
    fun aShortWalkDoesNotReturnAsInterruptedEvenWhenItsJournalCannotBeDeleted() = runTest {
        val active = recorder()
        active.start()
        runCurrent()
        walk(5, 0.0)
        journal.failRemove = true
        active.stop()
        runCurrent()

        assertThat(active.state.value).isEqualTo(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))
        assertThat(recorder().state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aKeptWalkGoesAcrossAsSoonAsItsJournalCanBeRemovedWithoutRestarting() = runTest {
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)
        recorder.start()
        runCurrent()
        walk(5, 0.0)
        walk(5, 10.0)
        walk(5, 20.0)
        journal.failRemove = true
        recorder.stop()
        runCurrent()

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(phone.offered).isEmpty()
        journal.failRemove = false
        advanceTimeBy(WatchWalkRetryPolicy.FIRST_DELAY_MILLIS)
        runCurrent()

        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly(kept.walkId)
    }

    @Test
    fun cleanupOfAKeptWalkNeverRemovesTheJournalOfANewRecording() = runTest {
        val recorder = recorder()
        recorder.start()
        runCurrent()
        walk(5, 0.0)
        walk(5, 10.0)
        walk(5, 20.0)
        journal.failRemove = true
        recorder.stop()
        runCurrent()
        recorder.acknowledge()
        runCurrent()
        journal.failRemove = false
        recorder.start()
        runCurrent()
        val current = recorder.state.value as WatchRecordingState.Active

        advanceTimeBy(WatchWalkRetryPolicy.FIRST_DELAY_MILLIS)
        runCurrent()

        assertThat((journal.entries.first() as WatchJournalEntry.Began).walkId).isEqualTo(current.walkId)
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
    fun theRefusalOfACopyThatASaveReplacedIsNeverToldOfTheNewVersion() = runTest {
        val phone = StoringPhone()
        val recorder = interruptedOverARefusedCopy(phone)
        val refused = refusedAfterTheStop(recorder)

        recorder.saveInterrupted()
        runCurrent()

        assertThat(refused.distinct()).containsExactly(false)
        assertThat(phone.storedWalks["walk-1"]?.points).hasSize(3)
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
    }

    /** The disk fails just after it took the new version: the list is still the one read before the Save. */
    @Test
    fun theRefusalOfAReplacedCopyIsNotToldWhileTheListOfWaitingHikesCannotBeRead() = runTest {
        val phone = StoringPhone()
        val recorder = interruptedOverARefusedCopy(phone)
        val refused = refusedAfterTheStop(recorder)
        journal.beforeRemove = { outbox.failListing = true }

        recorder.saveInterrupted()
        runCurrent()

        assertThat(refused.distinct()).containsExactly(false)
        assertThat(phone.offered).isEmpty()

        outbox.failListing = false
        sender.send()
        runCurrent()
        assertThat(refused.distinct()).containsExactly(false)
        assertThat(phone.storedWalks["walk-1"]?.points).hasSize(3)
        assertThat(sender.waiting.value.storedIds).containsExactly("walk-1")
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

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable(mayBeSettled = true))
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        outbox.failListing = false
        outbox.failReads = true
        recorder.retryRead()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable(mayBeSettled = true))
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        outbox.failReads = false
        recorder.retryRead()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly(kept.id)
    }

    @Test
    fun theAnswerForAnOlderVersionNeverDeletesTheLongerOneASaveRescuedOverIt() = runTest {
        interruptedJournal()
        val longerB = WatchRecordingFixtures.walk(id = "walk-b", startedAt = START_MILLIS - 600_000L, points = 6)
        val shorterB = longerB.copy(
            endedAtEpochMillis = longerB.points[3].timestampEpochMillis,
            points = longerB.points.take(4)
        )
        outbox.put(shorterB)
        // The longer walk-b was misfiled under walk-1, the journal's own id.
        outbox.putRaw("walk-1", START_MILLIS, WatchWalkCodec.encode(longerB))
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)

        // The phone stores the shorter walk-b; its answer is still on the way when Save repairs it.
        phone.delayAnswerFor = "walk-b"
        sender.send()
        runCurrent()
        recorder.saveInterrupted()
        runCurrent()
        assertThat(outbox.walk("walk-b")).isEqualTo(longerB)

        phone.releaseAnswer()
        runCurrent()

        assertThat(phone.storedWalks["walk-b"]).isEqualTo(longerB)
        assertThat(phone.storedWalks["walk-1"]?.id).isEqualTo("walk-1")
        assertThat(journal.bytes).isNull()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aVersionSavedUnderADerivedIdWaitsWhileItsJournalWillNotGoSoARestartMakesNoSecondHike() = runTest {
        interruptedJournal()
        val journalWalk = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val divergent = journalWalk.copy(
            points = journalWalk.points.dropLast(1) + journalWalk.points.last().copy(longitude = 19.001)
        )
        outbox.put(divergent)
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)

        // A send asked for between Save keeping the derived version and the journal failing to go.
        journal.failRemove = true
        journal.beforeRemove = { sender.send() }
        recorder.saveInterrupted()
        runCurrent()
        journal.beforeRemove = {}

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(kept.walkId).startsWith(WatchWalk.derivedIdPrefix("walk-1"))
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        journal.failRemove = false
        val relaunched = recorder(walkLink = phone)
        sender.send()
        runCurrent()

        assertThat(relaunched.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.offered).containsExactly("walk-1", kept.walkId)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aJournalThatLostAFixIsCoveredByTheIntactWalkAlreadyKeptAndNotOfferedAgain() = runTest {
        val fixes = listOf(5_000L to 0.0, 10_000L to 10.0, 15_000L to 20.0, 20_000L to 30.0)
        journal.bytes = journalBytes(fixes)
        val intact = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 25_000L)
        outbox.put(intact)
        journal.bytes = journalBytes(fixes, damaged = 1)
        clock.set(Instant.ofEpochMilli(START_MILLIS + 30_000L))
        val phone = StoringPhone()

        val recorder = recorder(walkLink = phone)
        sender.send()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.offered).containsExactly("walk-1")
        assertThat(phone.storedWalks["walk-1"]).isEqualTo(intact)
    }

    @Test
    fun aJournalThatLostAFixButRecordedOneTheKeptWalkLacksIsOfferedAgain() = runTest {
        val fixes = listOf(5_000L to 0.0, 10_000L to 10.0, 15_000L to 20.0, 20_000L to 30.0)
        journal.bytes = journalBytes(fixes.take(3))
        outbox.put(checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 60_000L))
        journal.bytes = journalBytes(fixes, damaged = 1)
        clock.set(Instant.ofEpochMilli(START_MILLIS + 30_000L))

        val recorder = recorder()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()
    }

    @Test
    fun theNotificationOfAnInterruptedWalkGoesOnceItIsSavedAndStaysAwayAfterThePhoneStoredIt() = runTest {
        interruptedJournal()
        val notification = FakeInterruptedHikeSurface()
        val phone = StoringPhone()
        val recorder = startedProcess(notification, phone)
        assertThat(notification.current).isInstanceOf(WatchRecordingState.Interrupted::class.java)

        // Kept, but its journal will not go yet: the walk is settled all the same.
        journal.failRemove = true
        recorder.saveInterrupted()
        runCurrent()
        assertThat(notification.current).isNull()

        journal.failRemove = false
        startedProcess(notification, phone)
        sender.send()
        runCurrent()
        assertThat(phone.stored).containsExactly("walk-1")
        assertThat(outbox.walkIds).isEmpty()

        startedProcess(notification, phone)
        assertThat(notification.current).isNull()
        assertThat(notification.shown).hasSize(1)
    }

    @Test
    fun theNotificationOfAnInterruptedWalkGoesOnceItIsDiscardedAndStaysAway() = runTest {
        interruptedJournal()
        val notification = FakeInterruptedHikeSurface()
        val recorder = startedProcess(notification)

        recorder.discard()
        runCurrent()
        assertThat(notification.current).isNull()

        startedProcess(notification)
        assertThat(notification.shown).hasSize(1)
    }

    @Test
    fun theNotificationOfAnInterruptedWalkGoesOnceItIsCarriedOnAndAWalkInterruptedAgainIsToldAgain() = runTest {
        interruptedJournal()
        val notification = FakeInterruptedHikeSurface()
        val recorder = startedProcess(notification)

        recorder.continueInterrupted()
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Active::class.java)
        assertThat(notification.current).isNull()

        // The process dies again mid-walk.
        startedProcess(notification)
        assertThat(notification.current).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(notification.shown).hasSize(2)
    }

    @Test
    fun noNotificationClaimsAHikeWhileTheDiskLeavesOpenWhetherOneWaits() = runTest {
        interruptedJournal()
        val notification = FakeInterruptedHikeSurface()
        journal.failReads = true
        val recorder = startedProcess(notification)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable(mayBeSettled = true))

        // The journal reads, but not whether its walk is kept already.
        journal.failReads = false
        outbox.failListing = true
        recorder.retryRead()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable(mayBeSettled = true))
        journal.failRemove = true
        recorder.discard()
        runCurrent()
        assertThat(notification.shown).isEmpty()
        assertThat(notification.hideCount).isEqualTo(0)

        outbox.failListing = false
        recorder.retryRead()
        advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS)
        runCurrent()
        assertThat(notification.current).isInstanceOf(WatchRecordingState.Interrupted::class.java)
    }

    @Test
    fun anInterruptedWalkThatStopWouldRefuseAsTooShortIsNotOffered() = runTest {
        val paused = WatchJournalEntry.Paused(START_MILLIS + 6_000L)
        val resumed = WatchJournalEntry.Resumed(START_MILLIS + 9_000L)
        val journals = listOf(
            journalBytes(emptyList()),
            journalBytes(listOf(5_000L to 0.0)),
            // One position on each side of a pause: no line between them.
            journalBytes(listOf(5_000L to 0.0)) + WatchJournalCodec.encodeLine(paused) +
                WatchJournalCodec.encodeLine(resumed) + pointLine(10_000L, 30.0)
        )
        for (bytes in journals) {
            journal.bytes = bytes
            clock.set(Instant.ofEpochMilli(START_MILLIS + LONG_AGO_MILLIS))
            val notification = FakeInterruptedHikeSurface()

            val recorder = startedProcess(notification)

            assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
            assertThat(notification.shown).isEmpty()
            assertThat(journal.bytes).isNull()
        }
    }

    @Test
    fun anInterruptedWalkOfTwoPositionsIsOfferedAndSoIsAShorterOneThatLostRecords() = runTest {
        clock.set(Instant.ofEpochMilli(START_MILLIS + LONG_AGO_MILLIS))
        journal.bytes = journalBytes(listOf(5_000L to 0.0, 10_000L to 10.0))
        assertThat(recorder().state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)

        journal.bytes = journalBytes(listOf(5_000L to 0.0, 10_000L to 10.0), damaged = 1)
        assertThat(recorder().state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(journal.bytes).isNotNull()
    }

    @Test
    fun aShortInterruptedWalkWhoseJournalCanNeitherGoNorBeEmptiedIsStillOffered() = runTest {
        clock.set(Instant.ofEpochMilli(START_MILLIS + LONG_AGO_MILLIS))
        journal.bytes = journalBytes(listOf(5_000L to 0.0))
        journal.failRemove = true
        journal.failWrites = true
        assertThat(recorder().state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)

        // One that can at least be emptied is done with.
        journal.failWrites = false
        assertThat(recorder().state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isEmpty()
    }

    /** A start of the app's process, as the app makes it: the surfaces first, then the journal. */
    private fun TestScope.startedProcess(
        notification: FakeInterruptedHikeSurface,
        walkLink: WearableMessageLink = link
    ): WatchRecorder {
        val recorder = recorder(load = false, walkLink = walkLink)
        val ongoing = object : OngoingRecordingSurface {
            override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

            override fun hide() = Unit
        }
        val phone = PhoneRecordingRepository(link, clock, backgroundScope)
        WatchSurfacesSync(
            phone,
            recorder.state,
            ongoing,
            notification,
            FakeWatchDistanceUnitSource(),
            {},
            backgroundScope
        ).start()
        recorder.load()
        // No service asks for the walk.
        advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS)
        runCurrent()
        return recorder
    }

    private inner class StoringPhone : WearableMessageLink {
        val offered = mutableListOf<String>()
        val stored = mutableListOf<String>()
        val storedWalks = mutableMapOf<String, WatchWalk>()

        /** The next offer of this walk is stored, but its answer waits for [releaseAnswer]. */
        var delayAnswerFor: String? = null
        private var delayedAnswer: WatchWalkAnswer? = null

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (capability == WatchLinkPaths.PHONE_CAPABILITY) listOf("phone") else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            val offer = WatchWalkTransferCodec.decodeOffer(payload) ?: return true
            offered += offer.walkId
            stored += offer.walkId
            outbox.walk(offer.walkId)?.let { storedWalks[offer.walkId] = it }
            val answer = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
            if (offer.walkId == delayAnswerFor) {
                delayAnswerFor = null
                delayedAnswer = answer
            } else {
                answer(answer)
            }
            return true
        }

        fun releaseAnswer() {
            answer(checkNotNull(delayedAnswer))
            delayedAnswer = null
        }

        private fun answer(answer: WatchWalkAnswer) {
            sender.receive(
                WearableMessage("phone", WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
            )
        }
    }

    /** An interrupted walk-1, whose shorter copy in the outbox [phone] refused, as the screens know. */
    private suspend fun TestScope.interruptedOverARefusedCopy(phone: WearableMessageLink): WatchRecorder {
        interruptedJournal()
        val full = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        val shorter = full.copy(
            endedAtEpochMillis = full.points[1].timestampEpochMillis,
            points = full.points.take(2)
        )
        outbox.put(shorter)
        val digest = WatchWalkCodec.digest(WatchWalkCodec.encode(shorter))
        outbox.markRejected(shorter.id, WatchWalkRejection(digest, phoneVersion = 1L, watchVersion = 1L))
        val recorder = recorder(walkLink = phone)
        sender.reload()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(sender.waiting.value.rejectedIds).containsExactly("walk-1")
        return recorder
    }

    /** At each change from the Stop on: whether the hike it kept is called refused. */
    private fun TestScope.refusedAfterTheStop(recorder: WatchRecorder): List<Boolean> {
        val refused = mutableListOf<Boolean>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            combine(recorder.state, sender.waiting, ::Pair).collect { (state, waiting) ->
                val kept = (state as? WatchRecordingState.Stopped)?.outcome as? WatchStopOutcome.Kept
                if (kept != null) refused += kept.walkId in waiting.rejectedIds
            }
        }
        return refused
    }

    private fun interruptedJournal() {
        journal.bytes = journalBytes(listOf(5_000L to 0.0, 10_000L to 10.0, 15_000L to 20.0))
        clock.set(Instant.ofEpochMilli(START_MILLIS + 20_000L))
    }

    /** The journal line of a position kept [at] after the start, [north] meters on, as the first after a pause. */
    private fun pointLine(at: Long, north: Double): ByteArray {
        val session = WatchRecordingSession.begin(WatchJournalEntry.Began("walk-1", START_MILLIS, null))
        val point = checkNotNull(session.admit(fixAt(START_MILLIS + at, north), START_MILLIS + at))
        return WatchJournalCodec.encodeLine(WatchJournalEntry.Point(WatchWalk.breakAt(point)))
    }

    /** A journal of walk-1 with a fix at each of [fixes], whose line [damaged] (if any) no longer reads. */
    private fun journalBytes(fixes: List<Pair<Long, Double>>, damaged: Int? = null): ByteArray {
        val began = WatchJournalEntry.Began("walk-1", START_MILLIS, null)
        val session = WatchRecordingSession.begin(began)
        var bytes = WatchJournalCodec.encodeLine(began)
        val encodeLine = WatchJournalCodec::encodeLine
        fixes.forEachIndexed { index, (at, north) ->
            val point = checkNotNull(session.admit(fixAt(START_MILLIS + at, north), START_MILLIS + at))
            val entry = WatchJournalEntry.Point(point)
            session.apply(entry)
            bytes += if (index == damaged) "{\"e\":\"point\",\"p\":{\n".encodeToByteArray() else encodeLine(entry)
        }
        return bytes
    }

    private companion object {
        /** Later than any walk goes on by itself. */
        const val LONG_AGO_MILLIS = 3_600_000L
    }
}
