package app.openhikes.wear.record

import android.app.Application
import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchJournalCodec
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchRecordingSession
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
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The service after Android ended the process under a hike and started it again: a new process, with
 * nothing in memory and no intent, over the journal the last one left.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchRecordingServiceRestartTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = TestClock(START_MILLIS)
    private val link = FakeWearableMessageLink()
    private val journal = InMemoryWatchJournalStore()
    private val outbox = InMemoryWatchWalkOutbox()
    private val location = FakeWatchLocationSource()
    private val starter = FakeRecordingServiceStarter()
    private val units = FakeWatchDistanceUnitSource()
    private val told = FakeInterruptedHikeSurface()
    private val taps = mutableListOf<RecordingTap>()

    /** A process of the watch app as its start leaves it, and the service Android creates in it. */
    private inner class Process(private val test: TestScope) {
        private val hikeClock = HikeClock(clock)
        private val io = UnconfinedTestDispatcher(test.testScheduler)
        private val scope = test.backgroundScope
        val phone = PhoneRecordingRepository(link, clock, scope)
        val recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = starter,
            tapper = { taps += it },
            phone = phone,
            follow = TrailFollowController(
                trails = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, scope),
                location = location,
                tapper = {},
                service = object : FollowServiceStarter {
                    override fun start(sessionId: Long) = true
                },
                junctionWarnings = { flowOf(true) },
                clock = hikeClock,
                scope = scope
            ),
            sender = WatchWalkSender(link, outbox, FakeWatchWalkRetryScheduler(), { false }, 1L, io, scope),
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = scope
        )
        private val surfaces =
            WatchSurfacesSync(phone, recorder.state, NoOngoingSurface, told, units, {}, scope)
        val service: WatchRecordingService = Robolectric.buildService(WatchRecordingService::class.java).get().also {
            it.recorder = recorder
            it.units = units
            it.clock = hikeClock
            it.surfacesSync = surfaces
            it.mainDispatcher = io
        }

        val state: WatchRecordingState
            get() = recorder.state.value

        init {
            surfaces.start()
            recorder.load()
            test.runCurrent()
        }

        fun restart(): Int = service.onStartCommand(null, 0, 1).also { test.runCurrent() }

        fun start(startId: Int): Int =
            service.onStartCommand(Intent(context, WatchRecordingService::class.java), 0, startId)
                .also { test.runCurrent() }
    }

    private object NoOngoingSurface : OngoingRecordingSurface {
        override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

        override fun hide() = Unit
    }

    /** The journal of a hike with a fix ten meters on every five seconds, cut off ten seconds ago. */
    private fun leaveAHikeUnderWay(fixes: Int = 3, isPaused: Boolean = false) {
        clock.set(Instant.ofEpochMilli(START_MILLIS))
        val began = WatchJournalEntry.Began("walk-1", START_MILLIS, null, HikeClock(clock).mark())
        val session = WatchRecordingSession.begin(began)
        val entries = mutableListOf<WatchJournalEntry>(began)
        repeat(fixes) { index ->
            val at = START_MILLIS + (index + 1) * 5_000L
            entries += WatchJournalEntry.Point(checkNotNull(session.admit(fixAt(at, index * 10.0), at)))
                .also(session::apply)
        }
        if (isPaused) entries += checkNotNull(session.pauseEntry(session.lastRecordedAtEpochMillis))
        journal.bytes = entries.map(WatchJournalCodec::encodeLine).reduce(ByteArray::plus)
        clock.advanceBy(Duration.ofMillis(session.lastRecordedAtEpochMillis + 10_000L - START_MILLIS))
    }

    private fun foregroundId(process: Process): Int? = shadowOf(process.service).lastForegroundNotification
        ?.let { shadowOf(process.service).lastForegroundNotificationId }

    @Test
    fun onlyAServiceHoldingAHikeAsksToBeStartedAgain() = runTest {
        val process = Process(this)
        process.recorder.start()
        runCurrent()
        assertThat(process.start(1)).isEqualTo(Service.START_STICKY)
        process.recorder.pause()
        runCurrent()
        assertThat(process.start(2)).isEqualTo(Service.START_STICKY)
        process.recorder.stop()
        runCurrent()
        assertThat(process.start(3)).isEqualTo(Service.START_NOT_STICKY)

        process.recorder.acknowledge()
        process.recorder.start()
        runCurrent()
        shadowOf(process.service).setThrowInStartForeground(REFUSAL)
        assertThat(process.start(4)).isEqualTo(Service.START_NOT_STICKY)
    }

    @Test
    fun aHikeGoesOnUnderItsNotificationWithTheTimeBetweenLeftOut() = runTest {
        leaveAHikeUnderWay()
        val process = Process(this)

        assertThat(process.restart()).isEqualTo(Service.START_STICKY)

        val active = process.state as WatchRecordingState.Active
        assertThat(active.walkId).isEqualTo("walk-1")
        assertThat(active.isPaused).isFalse()
        assertThat(active.clock.activeMillisAtAnchor).isEqualTo(15_000L)
        assertThat(location.listeners).isEqualTo(1)
        assertThat(foregroundId(process)).isEqualTo(WatchRecordingService.NOTIFICATION_ID)
        assertThat(shadowOf(process.service).isStoppedBySelf).isFalse()
        assertThat(starter.starts).isEqualTo(0)

        // The ground between is a break, and neither the wrist nor a notification said that it stopped.
        val before = active.distanceMeters
        clock.advanceBy(Duration.ofSeconds(5))
        location.fixes.tryEmit(fixAt(clock.nowEpochMillis(), 500.0))
        advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS * 2)
        runCurrent()
        assertThat((process.state as WatchRecordingState.Active).distanceMeters).isEqualTo(before)
        assertThat(taps).isEmpty()
        assertThat(told.shown).isEmpty()

        // Its end is the service's end, as in the process that started it.
        process.recorder.stop()
        runCurrent()
        assertThat(shadowOf(process.service).isStoppedBySelf).isTrue()
    }

    @Test
    fun aHikeThatCannotGoOnIsToldOfAndLeftAsItWas() = runTest {
        val whys = mapOf<String, (Process) -> Unit>(
            "foreground refused" to { shadowOf(it.service).setThrowInStartForeground(REFUSAL) },
            "location taken back" to { location.precise = false },
            "Location off" to { location.isOn.value = false },
            "the phone records" to { it.phone.receive(phoneRecording()) },
            "full storage" to { journal.failWrites = true }
        )
        for ((why, happened) in whys) {
            leaveAHikeUnderWay()
            location.precise = true
            location.isOn.value = true
            val left = journal.bytes
            val process = Process(this)
            happened(process)

            process.restart()

            assertWithMessage(why).that(process.state)
                .isEqualTo(WatchRecordingState.Interrupted(process.distance(), START_MILLIS + 15_000L))
            assertWithMessage(why).that(told.current).isEqualTo(process.state)
            assertWithMessage(why).that(journal.bytes).isEqualTo(left)
            assertWithMessage(why).that(location.listeners).isEqualTo(0)
            assertWithMessage(why).that(shadowOf(process.service).isStoppedBySelf).isTrue()
            told.hide()
        }
    }

    @Test
    fun aHikeThatRecordedNothingForFiveMinutesIsToldOfWithoutEnteringTheForeground() = runTest {
        leaveAHikeUnderWay()
        clock.advanceBy(Duration.ofMinutes(5))
        val process = Process(this)

        process.restart()

        assertThat(process.state).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(told.current).isEqualTo(process.state)
        assertThat(foregroundId(process)).isNull()
        assertThat(shadowOf(process.service).isStoppedBySelf).isTrue()
    }

    @Test
    fun theWatchsOwnClockChangedMeanwhileDoesNotDecideWhetherAHikeIsRecent() = runTest {
        for (changedBy in listOf(Duration.ofHours(2), Duration.ofHours(-2))) {
            leaveAHikeUnderWay()
            clock.set(clock.now().plus(changedBy))
            // Ten seconds have passed so far, and a second short of five minutes after this.
            clock.advanceBy(Duration.ofSeconds(289))
            val recent = Process(this)
            recent.restart()
            val active = recent.state as WatchRecordingState.Active
            assertWithMessage("$changedBy").that(active.clock.activeMillisAtAnchor).isEqualTo(15_000L)

            leaveAHikeUnderWay()
            clock.set(clock.now().plus(changedBy))
            clock.advanceBy(Duration.ofSeconds(290))
            val old = Process(this)
            old.restart()
            assertWithMessage("$changedBy").that(old.state).isInstanceOf(WatchRecordingState.Interrupted::class.java)
            told.hide()
        }
    }

    @Test
    fun aProcessEndedAgainAsTheHikeGoesOnLeavesItOneHikeWithNoGroundAdded() = runTest {
        leaveAHikeUnderWay()
        val first = Process(this)
        first.restart()
        val before = (first.state as WatchRecordingState.Active).distanceMeters

        clock.advanceBy(Duration.ofSeconds(30))
        val second = Process(this)
        second.restart()

        val active = second.state as WatchRecordingState.Active
        assertThat(active.walkId).isEqualTo("walk-1")
        assertThat(active.distanceMeters).isEqualTo(before)
        assertThat(active.clock.activeMillisAtAnchor).isEqualTo(15_000L)
        assertThat(outbox.walk("walk-1")).isNull()
    }

    @Test
    fun aHikeTheDiskWillNotReadIsToldOfForTheServiceHeldOne() = runTest {
        leaveAHikeUnderWay()
        journal.failReads = true
        val process = Process(this)

        process.restart()

        assertThat(process.state).isEqualTo(WatchRecordingState.Unreadable())
        assertThat(told.current).isEqualTo(process.state)
        assertThat(journal.bytes).isNotNull()
        assertThat(shadowOf(process.service).isStoppedBySelf).isTrue()
    }

    @Test
    fun aHikeTheDiskReadsOnlyTheSecondTimeGoesOn() = runTest {
        leaveAHikeUnderWay()
        journal.failReads = true
        val process = Process(this)
        journal.failReads = false

        process.restart()

        assertThat((process.state as WatchRecordingState.Active).walkId).isEqualTo("walk-1")
        assertThat(told.shown).isEmpty()
    }

    @Test
    fun aHikeTheHikerHadPausedStaysPausedHoweverLongAgo() = runTest {
        leaveAHikeUnderWay(isPaused = true)
        clock.advanceBy(Duration.ofHours(1))
        val process = Process(this)

        process.restart()

        assertThat((process.state as WatchRecordingState.Active).isPaused).isTrue()
        assertThat(location.listeners).isEqualTo(0)
        assertThat(foregroundId(process)).isEqualTo(WatchRecordingService.NOTIFICATION_ID)
        assertThat(told.shown).isEmpty()
    }

    @Test
    fun aHikeJustBegunGoesOnThoughItIsTooShortToKeep() = runTest {
        leaveAHikeUnderWay(fixes = 1)
        val process = Process(this)
        // Were no service to come, nothing would be said of it.
        assertThat(process.state).isEqualTo(WatchRecordingState.Idle())

        process.restart()

        assertThat((process.state as WatchRecordingState.Active).walkId).isEqualTo("walk-1")
        assertThat(location.listeners).isEqualTo(1)
    }

    @Test
    fun aHikeJustBegunThatCannotGoOnIsToldOf() = runTest {
        leaveAHikeUnderWay(fixes = 1)
        val process = Process(this)
        shadowOf(process.service).setThrowInStartForeground(REFUSAL)

        process.restart()

        assertThat(process.state).isInstanceOf(WatchRecordingState.Interrupted::class.java)
        assertThat(told.current).isEqualTo(process.state)
    }

    @Test
    fun aHikeTheHikerCarriedOnFirstIsLeftToThem() = runTest {
        leaveAHikeUnderWay()
        val process = Process(this)
        process.recorder.continueInterrupted()
        runCurrent()
        val carriedOn = journal.bytes

        process.restart()

        assertThat(process.state).isInstanceOf(WatchRecordingState.Active::class.java)
        assertThat(journal.bytes).isEqualTo(carriedOn)
        assertThat(location.timesAsked).isEqualTo(1)
        assertThat(shadowOf(process.service).isStoppedBySelf).isFalse()
    }

    @Test
    fun aRestartWithNothingUnderWayShowsNothingAndStops() = runTest {
        val process = Process(this)

        process.restart()

        assertThat(foregroundId(process)).isNull()
        assertThat(told.shown).isEmpty()
        assertThat(shadowOf(process.service).isStoppedBySelf).isTrue()
    }

    private fun Process.distance(): Double = (state as WatchRecordingState.Interrupted).distanceMeters

    private fun phoneRecording() = WearableMessage(
        "phone",
        WatchLinkPaths.RECORDING,
        WatchLinkCodec.encodeRecording(
            WatchPhoneRecording(state = WatchPhoneRecordingState.RECORDING, updatedAtEpochMillis = START_MILLIS)
        )
    )

    private companion object {
        val REFUSAL = IllegalStateException("startForeground not allowed")
    }
}
