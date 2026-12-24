package app.openhikes.wear.record

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingSession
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
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRecorderTest {
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()
    private val service = FakeRecordingServiceStarter()
    private lateinit var phone: PhoneRecordingRepository
    private lateinit var trails: WatchTrailRepository
    private lateinit var follow: TrailFollowController

    private lateinit var sender: WatchWalkSender

    private fun TestScope.recorder(load: Boolean = true, walkLink: WearableMessageLink = link): WatchRecorder {
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        phone = PhoneRecordingRepository(link, clock, backgroundScope)
        sender = WatchWalkSender(walkLink, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, backgroundScope)
        trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = {},
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true

                override fun stop() = Unit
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

    /** Moves the clock [seconds] on and reports a fix [metersNorth] of the start. */
    private fun TestScope.walk(seconds: Long, metersNorth: Double) {
        clock.advanceBy(Duration.ofSeconds(seconds))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), metersNorth))
        runCurrent()
    }

    private fun TestScope.started(): WatchRecorder = recorder().also {
        it.start()
        runCurrent()
    }

    private fun phonePush(state: WatchPhoneRecordingState, at: Long = 1L) = WearableMessage(
        sourceNodeId = "phone",
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(WatchPhoneRecording(state = state, updatedAtEpochMillis = at))
    )

    private fun WatchRecorder.active(): WatchRecordingState.Active = state.value as WatchRecordingState.Active

    @Test
    fun startingBeginsAJournalAndTheServiceAndListensForFixes() = runTest {
        val recorder = started()

        val active = recorder.active()
        assertThat(active.isPaused).isFalse()
        assertThat(active.hasFix).isFalse()
        assertThat(journal.entries.single()).isInstanceOf(WatchJournalEntry.Began::class.java)
        assertThat(service.starts).isEqualTo(1)
        assertThat(location.listeners).isEqualTo(1)
    }

    @Test
    fun eachKeptFixIsInTheJournalBeforeTheWalkCountsIt() = runTest {
        val recorder = started()

        walk(5, 0.0)
        walk(5, 10.0)
        walk(5, 20.0)

        assertThat(journal.entries.count { it is WatchJournalEntry.Point }).isEqualTo(3)
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(20.0)
        assertThat(recorder.active().hasFix).isTrue()
    }

    @Test
    fun aFixTheDiskCannotTakeIsNotCounted() = runTest {
        val recorder = started()
        walk(5, 0.0)
        journal.failWrites = true

        walk(5, 10.0)

        assertThat(journal.entries.count { it is WatchJournalEntry.Point }).isEqualTo(1)
        assertThat(recorder.active().distanceMeters).isEqualTo(0.0)
    }

    @Test
    fun aFullDiskMidWalkSaysSoKeepsWhatIsOnDiskAndRecoversWhenSpaceIsBack() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        val written = journal.bytes!!.copyOf()
        journal.failWrites = true

        walk(5, 20.0)
        walk(5, 30.0)

        assertThat(recorder.active().storageFull).isTrue()
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
        assertThat(journal.bytes).isEqualTo(written)

        journal.failWrites = false
        walk(5, 40.0)

        assertThat(recorder.active().storageFull).isFalse()
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(40.0)
    }

    @Test
    fun pausingStopsAskingForLocationAndTheGroundCoveredIsNeverDistance() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)

        recorder.pause()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(location.listeners).isEqualTo(0)

        clock.advanceBy(Duration.ofMinutes(10))
        recorder.resume()
        runCurrent()
        walk(5, 900.0)
        walk(5, 910.0)

        assertThat(location.listeners).isEqualTo(1)
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(20.0)
        assertThat(journal.entries.filterIsInstance<WatchJournalEntry.Paused>()).hasSize(1)
        assertThat(journal.entries.filterIsInstance<WatchJournalEntry.Resumed>()).hasSize(1)
    }

    @Test
    fun pausingWithTheStorageFullStopsTheClockAndTheFixesAndTheBreakIsWrittenOnceThereIsSpace() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        journal.failWrites = true

        recorder.pause()
        runCurrent()

        assertPausedWithTheBreakWrittenOnceThereIsSpace(recorder)
        assertThat(recorder.active().serviceRefused).isFalse()
    }

    @Test
    fun aServiceLostWithTheStorageFullStopsTheClockAndTheFixesAndTheBreakIsWrittenOnceThereIsSpace() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        journal.failWrites = true

        recorder.onServiceRefused()
        runCurrent()

        assertThat(recorder.active().serviceRefused).isTrue()
        assertPausedWithTheBreakWrittenOnceThereIsSpace(recorder)
    }

    /** A walk paused ten seconds and ten meters in, whose pause the full disk of [journal] did not take. */
    private fun TestScope.assertPausedWithTheBreakWrittenOnceThereIsSpace(recorder: WatchRecorder) {
        val pausedAt = clock.nowEpochMillis()
        val written = journal.bytes!!.copyOf()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(location.listeners).isEqualTo(0)

        // Minutes go by, on foot, with the disk still full.
        walk(300, 400.0)
        advanceTimeBy(Duration.ofMinutes(5).toMillis())
        assertThat(recorder.active().clock.activeMillisAt(clock.nowEpochMillis())).isEqualTo(10_000L)
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(10.0)
        assertThat(recorder.active().storageFull).isTrue()
        assertThat(journal.bytes).isEqualTo(written)

        // There is space again, and nobody touches the watch: the pause is written as it was made.
        journal.failWrites = false
        advanceTimeBy(Duration.ofMinutes(1).toMillis())
        assertThat(journal.entries.last()).isEqualTo(WatchJournalEntry.Paused(pausedAt))
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().storageFull).isFalse()

        recorder.resume()
        runCurrent()
        walk(5, 900.0)
        walk(5, 910.0)
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(20.0)
        assertThat(journal.entries.filterIsInstance<WatchJournalEntry.Paused>()).hasSize(1)
        val replayed = checkNotNull(WatchRecordingSession.replay(journal.entries))
        assertThat(replayed.distanceMeters).isWithin(0.5).of(20.0)
        assertThat(replayed.activeMillisAt(clock.nowEpochMillis())).isEqualTo(20_000L)
    }

    @Test
    fun stopKeepsTheWalkForThePhoneThenLetsTheJournalGo() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        walk(5, 20.0)

        recorder.stop()
        runCurrent()

        val stopped = recorder.state.value as WatchRecordingState.Stopped
        val kept = stopped.outcome as WatchStopOutcome.Kept
        assertThat(outbox.walkIds).containsExactly(kept.walkId)
        assertThat(outbox.walk(kept.walkId)!!.points).hasSize(3)
        assertThat(kept.distanceMeters).isWithin(0.5).of(20.0)
        assertThat(journal.bytes).isNull()
        assertThat(location.listeners).isEqualTo(0)
    }

    @Test
    fun aWalkWithNothingToDrawIsTooShortToKeep() = runTest {
        val recorder = started()
        walk(5, 0.0)

        recorder.stop()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Stopped(WatchStopOutcome.TooShort))
        assertThat(outbox.walkIds).isEmpty()
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aWalkThatCannotBeSavedKeepsItsJournalUntilItIs() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)
        outbox.failWrites = true

        recorder.stop()
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Unsaved::class.java)
        assertThat(journal.bytes).isNotNull()

        outbox.failWrites = false
        recorder.retrySave()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
        assertThat(outbox.walkIds).hasSize(1)
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aPhoneRecordingOutranksTheWatchs() = runTest {
        val recorder = recorder()
        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING))

        recorder.start()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
        assertThat(journal.bytes).isNull()
        // Started on the tap, before the phone answered; nothing needs it now, so it stops itself.
        assertThat(service.starts).isEqualTo(1)
        assertThat(recorder.state.value.needsService).isFalse()
    }

    @Test
    fun startWaitsForThePhoneToSayItIsNotRecording() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()

        recorder.start()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))

        advanceTimeBy(5_001L)

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Active::class.java)
    }

    @Test
    fun aPhoneThatAnswersItIsRecordingWhileStartWaitsWins() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        recorder.start()
        runCurrent()

        phone.receive(phonePush(WatchPhoneRecordingState.PAUSED))
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
    }

    /**
     * The phone began recording after its last answer, and the push that said so was lost. The next
     * ask is out, and the screen goes on saying that nothing records there: Start waits all the same.
     */
    private fun TestScope.assertStartWaitsForTheAnswerUnderWay(recorder: WatchRecorder) {
        assertThat(phone.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        clock.advanceBy(Duration.ofMinutes(1))
        phone.requestReading()
        runCurrent()

        recorder.start()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        assertThat(journal.bytes).isNull()

        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING, at = 2L))
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aPhoneThatBeganRecordingSinceItsSilenceWinsOverAStartWhileItIsAskedAgain() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)

        assertStartWaitsForTheAnswerUnderWay(recorder)
    }

    @Test
    fun aPhoneThatBeganRecordingSinceItSaidItWasNotWinsOverAStartWhileItIsAskedAgain() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        phone.requestReading()
        runCurrent()
        phone.receive(phonePush(WatchPhoneRecordingState.IDLE))

        assertStartWaitsForTheAnswerUnderWay(recorder)
    }

    @Test
    fun aStartOnAnAnswerFromHoursAgoAsksThePhoneFirst() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        clock.advanceBy(Duration.ofHours(3))

        recorder.start()
        runCurrent()

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(2)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING))
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.PHONE_RECORDING))
    }

    @Test
    fun aStartThatHearsNothingInTimeBeginsNothingThoughTheLastAnswerWasNotRecording() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        phone.requestReading()
        recorder.start()

        // Asked once more meanwhile, so the phone's silence is counted from later.
        advanceTimeBy(4_000L)
        phone.requestReading()
        advanceTimeBy(3_001L)

        assertThat(phone.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.CHECKING_PHONE))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aStartWhileThePhoneIsAskedAgainGoesAheadOnceThePhoneStaysSilentOrIsGone() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val silent = recorder()
        phone.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        phone.requestReading()
        silent.start()
        runCurrent()
        assertThat(silent.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1L)
        assertThat(silent.state.value).isInstanceOf(WatchRecordingState.Active::class.java)

        journal.bytes = null
        val gone = recorder()
        phone.requestReading()
        gone.start()
        runCurrent()
        assertThat(gone.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        phone.phoneReachabilityChanged(isReachable = false)
        runCurrent()
        assertThat(gone.state.value).isInstanceOf(WatchRecordingState.Active::class.java)
    }

    @Test
    fun theServiceStartsOnTheTapBeforeStartWaitsForThePhone() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()

        recorder.start()
        runCurrent()

        assertThat(service.starts).isEqualTo(1)
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(isStarting = true))
        assertThat(recorder.state.value.needsService).isTrue()
    }

    @Test
    fun aStartAndroidRefusesBeginsNothingAndSaysSo() = runTest {
        service.refuses = true
        val recorder = recorder()

        recorder.start()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.SERVICE))
        assertThat(journal.bytes).isNull()
        assertThat(location.listeners).isEqualTo(0)
    }

    @Test
    fun aServiceThatCannotStayWhileStartWaitsForThePhoneEndsTheStartRefused() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val recorder = recorder()
        recorder.start()
        runCurrent()

        // The hiker lowered the wrist: the service could not enter the foreground.
        recorder.onServiceRefused()
        phone.receive(phonePush(WatchPhoneRecordingState.IDLE))
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.SERVICE))
        assertThat(journal.bytes).isNull()
        assertThat(location.listeners).isEqualTo(0)
    }

    @Test
    fun aWalkWhoseServiceIsLostIsPausedAndSaysWhyNeverShownRecordingWithoutFixes() = runTest {
        val recorder = started()
        walk(5, 0.0)
        walk(5, 10.0)

        recorder.onServiceRefused()
        runCurrent()

        val paused = recorder.active()
        assertThat(paused.isPaused).isTrue()
        assertThat(paused.serviceRefused).isTrue()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(journal.entries.last()).isInstanceOf(WatchJournalEntry.Paused::class.java)

        service.refuses = true
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isTrue()
        assertThat(recorder.active().serviceRefused).isTrue()

        service.refuses = false
        recorder.resume()
        runCurrent()
        assertThat(recorder.active().isPaused).isFalse()
        assertThat(recorder.active().serviceRefused).isFalse()
        assertThat(location.listeners).isEqualTo(1)
    }

    @Test
    fun aContinueAndroidRefusesLeavesTheWalkInterruptedAndSaysSo() = runTest {
        interruptedJournal()
        val recorder = recorder()
        service.refuses = true

        recorder.continueInterrupted()
        runCurrent()

        val interrupted = recorder.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.refusal).isEqualTo(WatchStartRefusal.SERVICE)
        assertThat(interrupted.isStarting).isFalse()
        assertThat(location.listeners).isEqualTo(0)
    }

    @Test
    fun withoutPreciseLocationNothingStarts() = runTest {
        location.precise = false
        val recorder = recorder()

        recorder.start()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.NEEDS_LOCATION))
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aFullDiskAtStartRecordsNothingAndSaysSo() = runTest {
        journal.failWrites = true
        val recorder = recorder()

        recorder.start()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle(WatchStartRefusal.STORAGE))
        assertThat(recorder.state.value.needsService).isFalse()

        recorder.acknowledge()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
    }

    @Test
    fun aWalkBegunWhileFollowingATrailIsNamedAfterIt() = runTest {
        val recorder = recorder()
        val trail = checkNotNull(WatchLinkCodec.encodeTrail(watchTrail(title = "Ridge")))
        trails.receive(WearableMessage("phone", WatchLinkPaths.TRAIL, trail))
        runCurrent()
        assertThat(follow.start("hike-1")).isTrue()

        recorder.start()
        runCurrent()

        assertThat(recorder.active().trailName).isEqualTo("Ridge")
        assertThat((journal.entries.first() as WatchJournalEntry.Began).trailName).isEqualTo("Ridge")
    }

    @Test
    fun aWalkInterruptedByTheProcessDyingComesBackToBeChosen() = runTest {
        interruptedJournal()

        val recorder = recorder()

        val interrupted = recorder.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.stoppedAtEpochMillis).isEqualTo(START_MILLIS + 15_000L)
        assertThat(interrupted.distanceMeters).isWithin(0.5).of(20.0)

        recorder.start()
        runCurrent()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
    }

    @Test
    fun continuingAnInterruptedWalkMakesTheGapAPause() = runTest {
        interruptedJournal()
        val recorder = recorder()
        clock.advanceBy(Duration.ofHours(1))

        recorder.continueInterrupted()
        runCurrent()
        walk(5, 2_000.0)
        walk(5, 2_010.0)

        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(30.0)
        assertThat(service.starts).isEqualTo(1)
        val gap = journal.entries.filterIsInstance<WatchJournalEntry.Paused>().single()
        assertThat(gap.atEpochMillis).isEqualTo(START_MILLIS + 15_000L)
        recorder.stop()
        runCurrent()
        val walk = outbox.walk(outbox.walkIds.single())!!
        assertThat(walk.points.count { it.hasFlag(RecordingPointFlags.RESUMED) }).isEqualTo(1)
    }

    @Test
    fun aPhoneRecordingStillOutranksContinuingTheWatchs() = runTest {
        interruptedJournal()
        val recorder = recorder()
        phone.receive(phonePush(WatchPhoneRecordingState.RECORDING))

        recorder.continueInterrupted()
        runCurrent()

        val interrupted = recorder.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.refusal).isEqualTo(WatchStartRefusal.PHONE_RECORDING)
        assertThat(interrupted.needsService).isFalse()
    }

    @Test
    fun savingAnInterruptedWalkEndsItWhenItLastRecorded() = runTest {
        interruptedJournal()
        val recorder = recorder()
        clock.advanceBy(Duration.ofHours(3))

        recorder.saveInterrupted()
        runCurrent()

        val walk = outbox.walk(outbox.walkIds.single())!!
        assertThat(walk.endedAtEpochMillis).isEqualTo(START_MILLIS + 15_000L)
        assertThat(journal.bytes).isNull()
        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Stopped::class.java)
    }

    @Test
    fun discardingAnInterruptedWalkLetsItGoAndAFailedDiscardSaysSo() = runTest {
        interruptedJournal()
        val recorder = recorder()
        journal.failRemove = true

        recorder.discard()
        runCurrent()
        assertThat((recorder.state.value as WatchRecordingState.Interrupted).discardFailed).isTrue()

        journal.failRemove = false
        recorder.discard()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aJournalThatCannotBeReadIsNeitherAWalkNorNone() = runTest {
        journal.bytes = "garbage".encodeToByteArray()
        val recorder = recorder()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable())

        recorder.start()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Unreadable())
        assertThat(journal.bytes).isNotNull()

        recorder.discard()
        runCurrent()
        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
    }

    @Test
    fun aJournalReadAgainAfterItWasRepairedComesBackAsTheWalk() = runTest {
        journal.bytes = "garbage".encodeToByteArray()
        val recorder = recorder()
        interruptedJournal()

        recorder.retryRead()
        runCurrent()

        assertThat(recorder.state.value).isInstanceOf(WatchRecordingState.Interrupted::class.java)
    }

    @Test
    fun aWalkKeptJustBeforeTheProcessDiedIsNotOfferedAgain() = runTest {
        interruptedJournal()
        val kept = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        outbox.put(kept)

        val recorder = recorder()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(outbox.walkIds).containsExactly(kept.id)
    }

    @Test
    fun anEmptyJournalIsNoWalk() = runTest {
        journal.bytes = ByteArray(0)

        val recorder = recorder()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
    }

    @Test
    fun aFixWithACourseOfAFullTurnIsKeptAndTheWholeWalkComesBackAfterTheProcessDied() = runTest {
        val recorder = started()
        walk(5, 0.0)
        clock.advanceBy(Duration.ofSeconds(5))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), 10.0).copy(courseDegrees = 360.0, speedMps = 1.2))
        runCurrent()
        listOf(20.0, 30.0, 40.0, 50.0).forEach { walk(5, it) }
        assertThat(recorder.active().distanceMeters).isWithin(0.5).of(50.0)
        val written = journal.bytes!!.copyOf()

        // The process dies; the next one reads the journal back.
        val next = recorder()

        assertThat(journal.bytes).isEqualTo(written)
        assertThat((next.state.value as WatchRecordingState.Interrupted).distanceMeters).isWithin(0.5).of(50.0)
        next.saveInterrupted()
        runCurrent()
        assertThat(outbox.walk(outbox.walkIds.single())!!.points).hasSize(6)
    }

    @Test
    fun aJournalLineThatNoLongerReadsCostsThatLineAndNothingIsDeletedBeforeTheHikerChooses() = runTest {
        interruptedJournal()
        val lines = journal.bytes!!.decodeToString().lines().filter { it.isNotEmpty() }
        journal.bytes =
            (listOf(lines[0], "{\"e\":\"po#{", lines[2], lines[3]).joinToString("\n") + "\n").encodeToByteArray()
        val written = journal.bytes!!.copyOf()

        val recorder = recorder()

        val interrupted = recorder.state.value as WatchRecordingState.Interrupted
        assertThat(interrupted.stoppedAtEpochMillis).isEqualTo(START_MILLIS + 15_000L)
        assertThat(journal.bytes).isEqualTo(written)
        recorder.saveInterrupted()
        runCurrent()
        assertThat(outbox.walk(outbox.walkIds.single())!!.points).hasSize(2)
    }

    @Test
    fun aWalkKeptBeforeTheProcessDiedIsNotSentWhileTheJournalIsReadSoItIsNeverTakenForAnInterruptedOne() = runTest {
        interruptedJournal()
        val kept = checkNotNull(WatchRecordingSession.replay(journal.entries)).finish(START_MILLIS + 15_000L)
        outbox.put(kept)
        val phone = StoringPhone()
        val recorder = recorder(load = false, walkLink = phone)

        // The app's start: a round of sending, and the journal read, both at once.
        sender.send()
        recorder.load()
        runCurrent()

        assertThat(recorder.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly(kept.id)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun aKeptWalkWhoseJournalWouldNotGoIsNotSentUntilItGoesSoItCanNeverBeCarriedOnAfterArriving() = runTest {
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
        sender.send()
        runCurrent()

        val kept = (recorder.state.value as WatchRecordingState.Stopped).outcome as WatchStopOutcome.Kept
        assertThat(journal.bytes).isNotNull()
        assertThat(phone.offered).isEmpty()

        // The next launch finds the journal beside its kept walk; it still will not go.
        val relaunched = recorder(walkLink = phone)
        sender.send()
        runCurrent()
        assertThat(relaunched.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(phone.offered).isEmpty()

        // Once it goes, the walk does, at the next ask.
        journal.failRemove = false
        val again = recorder(walkLink = phone)
        sender.send()
        runCurrent()
        assertThat(again.state.value).isEqualTo(WatchRecordingState.Idle())
        assertThat(journal.bytes).isNull()
        assertThat(phone.stored).containsExactly(kept.walkId)
    }

    @Test
    fun theWalkBeingRecordedOrWaitedOnIsNeverOffered() = runTest {
        interruptedJournal()
        val phone = StoringPhone()
        val recorder = recorder(walkLink = phone)
        outbox.put(WatchRecordingFixtures.walk(id = "walk-1"))

        sender.send()
        runCurrent()
        assertThat(phone.offered).isEmpty()

        recorder.continueInterrupted()
        runCurrent()
        sender.send()
        runCurrent()
        assertThat(phone.offered).isEmpty()
    }

    /** A phone in reach that stores at once whatever walk it is offered, so a round is over in a step. */
    private inner class StoringPhone : WearableMessageLink {
        val offered = mutableListOf<String>()
        val stored = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> =
            if (capability == WatchLinkPaths.PHONE_CAPABILITY) listOf("phone") else emptyList()

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            val offer = WatchWalkTransferCodec.decodeOffer(payload) ?: return true
            offered += offer.walkId
            stored += offer.walkId
            val answer = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
            sender.receive(
                WearableMessage(nodeId, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
            )
            return true
        }
    }

    /** A journal left by a walk of three fixes whose process died at the third. */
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
