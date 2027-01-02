package app.openhikes.wear.ui

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WatchWalkTransferCodec
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.WatchJournalEntry
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.model.WatchTrailShelf
import app.openhikes.core.model.WatchWalkAnswer
import app.openhikes.core.testing.FakeWatchWalkRetryScheduler
import app.openhikes.core.testing.InMemoryWatchWalkOutbox
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.TrailFollowController
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeRecordingServiceStarter
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.FakeWatchLocationSource
import app.openhikes.wear.record.InMemoryWatchJournalStore
import app.openhikes.wear.record.WatchAndPhoneRecordingCheck
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.surfaces.FakeInterruptedHikeSurface
import app.openhikes.wear.surfaces.OngoingRecordingSurface
import app.openhikes.wear.surfaces.WatchSurfacesSync
import app.openhikes.wear.trail.InMemoryWatchMapPictureStore
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.METERS_PER_DEGREE
import app.openhikes.wear.trail.WatchTrailMapRepository
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * The home screen's model, against the real walk sender and recorder: its process starting sends
 * nothing, and the home screen coming on screen offers the walks kept for the phone, once a
 * showing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrailsViewModelTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val clock = TestClock(WatchRecordingFixtures.START_MILLIS)
    private val outbox = InMemoryWatchWalkOutbox()
    private val journal = InMemoryWatchJournalStore()
    private val interrupted = FakeInterruptedHikeSurface()
    private val phone = PhoneDouble()
    private val trailStore = InMemoryWatchTrailStore()
    private val location = FakeWatchLocationSource()
    private val taps = mutableListOf<JunctionCue>()
    private lateinit var sender: WatchWalkSender
    private lateinit var mirror: PhoneRecordingRepository
    private lateinit var recorder: WatchRecorder

    /** The phone, in reach, storing every walk offered to it whole at once. */
    private inner class PhoneDouble : WearableMessageLink {
        val sent = mutableListOf<String>()

        override val messages: Flow<WearableMessage> = emptyFlow()

        override suspend fun nearbyPeers(capability: String): List<String> = listOf(PHONE)

        override suspend fun send(nodeId: String, path: String, payload: ByteArray): Boolean {
            sent += path
            if (path == WatchLinkPaths.WALK_OFFER) {
                WatchWalkTransferCodec.decodeOffer(payload)?.let { offer ->
                    val answer = WatchWalkAnswer.Stored(offer.walkId, offer.digest)
                    sender.receive(
                        WearableMessage(PHONE, WatchLinkPaths.WALK_ANSWER, WatchWalkTransferCodec.encodeAnswer(answer))
                    )
                }
            }
            return true
        }
    }

    /** A process of the watch's app as its start leaves it: the journal read, nothing asked for. */
    private fun TestScope.process(): TrailsViewModel {
        val hikeClock = HikeClock(clock)
        val io = UnconfinedTestDispatcher(testScheduler)
        mirror = PhoneRecordingRepository(phone, clock, backgroundScope)
        sender = WatchWalkSender(
            phone,
            outbox,
            FakeWatchWalkRetryScheduler(),
            WatchAndPhoneRecordingCheck({ recorder }, mirror, clock),
            1L,
            io,
            backgroundScope
        )
        val trails = WatchTrailRepository(phone, trailStore, clock, backgroundScope)
        val follow = TrailFollowController(
            trails = trails,
            location = location,
            tapper = { taps += it },
            service = object : FollowServiceStarter {
                override fun start(sessionId: Long) = true
            },
            junctionWarnings = { flowOf(true) },
            clock = hikeClock,
            scope = backgroundScope
        )
        recorder = WatchRecorder(
            journal = journal,
            outbox = outbox,
            location = location,
            service = FakeRecordingServiceStarter(),
            tapper = {},
            phone = mirror,
            follow = follow,
            sender = sender,
            autoPauseSwitch = { flowOf(true) },
            clock = hikeClock,
            ioDispatcher = io,
            scope = backgroundScope
        )
        val ongoing = object : OngoingRecordingSurface {
            override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) = Unit

            override fun hide() = Unit
        }
        val units = FakeWatchDistanceUnitSource()
        val surfaces = WatchSurfacesSync(mirror, recorder.state, ongoing, interrupted, units, {}, backgroundScope)
        surfaces.start()
        // What the app's start does with a walk kept for the phone: it reads the journal, no more.
        recorder.load()
        runCurrent()
        val maps = WatchTrailMapRepository(phone, InMemoryWatchMapPictureStore(), trails, { false }, backgroundScope)
        return TrailsViewModel(trails, maps, follow, location, mirror, recorder, sender, surfaces)
    }

    @Test
    fun theHomeRowSettlesOnItsOwnAndAsksAgainOnlyAfterAQuietInterval() = runTest {
        val viewModel = process()
        assertThat(viewModel.phone.value.display).isEqualTo(WatchPhoneRecordingDisplay.Checking)
        viewModel.onHomeShown()
        runCurrent()
        assertThat(phone.sent).containsExactly(WatchLinkPaths.RECORDING_REQUEST)

        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS)
        runCurrent()
        assertThat(viewModel.phone.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        viewModel.onHomeShown()
        runCurrent()
        assertThat(phone.sent).hasSize(1)

        clock.advanceBy(Duration.ofHours(1))
        viewModel.onHomeShown()
        runCurrent()
        assertThat(phone.sent.count { it == WatchLinkPaths.RECORDING_REQUEST }).isEqualTo(2)
        val recording = WatchPhoneRecording(state = WatchPhoneRecordingState.RECORDING, updatedAtEpochMillis = 1L)
        mirror.receive(WearableMessage(PHONE, WatchLinkPaths.RECORDING, WatchLinkCodec.encodeRecording(recording)))
        assertThat(viewModel.phone.value.display).isInstanceOf(WatchPhoneRecordingDisplay.Active::class.java)
    }

    /** Opening the app is an ask for the pictures a kept trail still lacks. */
    @Test
    fun openingTheAppAsksThePhoneForTheMapOfAKeptTrail() = runTest {
        trailStore.stored = WatchTrailShelf().accept(watchTrail(), nowEpochMillis = 1L).first
        val viewModel = process()
        assertThat(phone.sent).doesNotContain(WatchLinkPaths.TRAIL_MAP_REQUEST)

        viewModel.onShown()
        runCurrent()

        assertThat(phone.sent).contains(WatchLinkPaths.TRAIL_MAP_REQUEST)
    }

    @Test
    fun anInterruptedHikeIsToldOnceTheHikerAllowsNotificationsHereOrInTheSettings() = runTest {
        val waysToAllow = listOf(TrailsViewModel::onNotificationsAnswered, TrailsViewModel::onShown)
        for (comeBack in waysToAllow) {
            val told = interrupted.shown.size
            interrupted.isAllowed = false
            journal.begin(WatchJournalEntry.Began("walk-1", WatchRecordingFixtures.START_MILLIS, null))
            journal.append(WatchRecordingFixtures.walk().points.map { WatchJournalEntry.Point(it) })
            val viewModel = process()
            assertThat(interrupted.shown).hasSize(told)

            interrupted.isAllowed = true
            comeBack(viewModel)
            advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS)
            runCurrent()

            assertThat(interrupted.shown).hasSize(told + 1)
        }
    }

    @Test
    fun theProcessStartingOffersNothingAndTheHomeScreenComingOnScreenOffersTheWalksOnce() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val viewModel = process()
        advanceTimeBy(3_600_000L)
        assertThat(phone.sent.filter { it.startsWith(WALK_PATHS) }).isEmpty()

        viewModel.onShown()
        runCurrent()

        assertThat(phone.sent.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(1)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun eachShowingIsAnAskOfItsOwn() = runTest {
        val viewModel = process()
        viewModel.onShown()
        runCurrent()

        outbox.put(WatchRecordingFixtures.walk(id = "next"))
        viewModel.onShown()
        runCurrent()

        assertThat(phone.sent.count { it == WatchLinkPaths.WALK_OFFER }).isEqualTo(1)
        assertThat(outbox.walkIds).isEmpty()
    }

    @Test
    fun theHikerOpeningTheAppDuringAPhoneRecordingStillSendsAsBefore() = runTest {
        outbox.put(WatchRecordingFixtures.walk())
        val viewModel = process()
        mirror.receive(
            WearableMessage(
                PHONE,
                WatchLinkPaths.RECORDING,
                WatchLinkCodec.encodeRecording(
                    WatchPhoneRecording(state = WatchPhoneRecordingState.RECORDING, updatedAtEpochMillis = 1L)
                )
            )
        )

        viewModel.onShown()
        runCurrent()

        assertThat(outbox.walkIds).isEmpty()
    }

    /** One fix of a hiker walking north, [north] and [east] of the trailhead in meters. */
    private fun TestScope.walkTo(north: Int, east: Int = 0) {
        clock.set(clock.now().plusMillis(7_000L))
        location.fixes.tryEmit(
            LocationFix(
                latitude = 46.0 + north / METERS_PER_DEGREE,
                longitude = 8.0 + east / METERS_PER_DEGREE,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                courseDegrees = 0.0,
                speedMps = 1.4
            )
        )
        runCurrent()
    }

    /** More than 1 km off the trail its junction warnings stop, until the hiker opens the app. */
    @Test
    fun openingTheAppBackOnTheTrailStartsItsJunctionWarningsAgainWithoutAskingForLocationTwice() = runTest {
        trailStore.stored = WatchTrailShelf(trails = listOf(watchTrail()))
        val viewModel = process()
        viewModel.onShown()
        runCurrent()

        fun warningsPastTheJunction(isOpened: Boolean): List<Boolean> {
            taps.clear()
            assertThat(viewModel.follow("hike-1")).isTrue()
            runCurrent()
            for (north in 0..500 step 10) walkTo(north)
            walkTo(north = 500, east = 2_000)
            for (north in 500..700 step 10) walkTo(north)
            if (isOpened) viewModel.onShown()
            for (north in 710..1_100 step 10) walkTo(north)
            assertThat(location.listeners).isEqualTo(1)
            return taps.map { it.isImminent }
        }

        assertThat(warningsPastTheJunction(isOpened = false)).isEmpty()
        assertThat(warningsPastTheJunction(isOpened = true)).containsExactly(false, true).inOrder()
    }

    @Test
    fun aRemovalTheWatchCouldNotSaveIsShownUntilARetryRemovesTheTrail() = runTest {
        trailStore.stored = WatchTrailShelf(trails = listOf(watchTrail()))
        val viewModel = process()
        viewModel.onShown()
        runCurrent()

        trailStore.failWrite = true
        viewModel.remove("hike-1")
        runCurrent()
        assertThat(viewModel.removeFailedHikeId.value).isEqualTo("hike-1")
        assertThat(viewModel.shelf.value?.trail("hike-1")).isNotNull()

        trailStore.failWrite = false
        viewModel.remove("hike-1")
        assertThat(viewModel.removeFailedHikeId.value).isNull()
        runCurrent()
        assertThat(viewModel.removeFailedHikeId.value).isNull()
        assertThat(viewModel.shelf.value?.trail("hike-1")).isNull()
    }

    private companion object {
        const val PHONE = "phone"

        /** Every walk message's path begins so. */
        val WALK_PATHS = WatchLinkPaths.WALK_OFFER.substringBeforeLast('/')
    }
}
