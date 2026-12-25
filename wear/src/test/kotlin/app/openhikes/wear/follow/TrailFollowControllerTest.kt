package app.openhikes.wear.follow

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.TrailJunction
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchTrail
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.METERS_PER_DEGREE
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrailFollowControllerTest {
    private val link = FakeWearableMessageLink().apply {
        setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
    }
    private val clock = TestClock(Instant.ofEpochMilli(START))
    private val location = FakeLocation()
    private val taps = mutableListOf<JunctionCue>()
    private val service = FakeService()

    /** Run as the wrist is tapped. */
    private var onTap: () -> Unit = {}

    /** The phone's Junction Warnings switch, on but where a test turns it. */
    private val warnings = MutableStateFlow(true)

    private class FakeLocation : WatchLocationSource {
        var precise = true
        var isOn = true
        var hasProvider = true
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

        /** Ends the fixes, as the watch's Location going off does. */
        val ended = CompletableDeferred<Unit>()

        override fun hasPreciseLocation(): Boolean = precise

        override fun isLocationOn(): Boolean = isOn

        override fun locationOn(): Flow<Boolean> = flowOf(isOn)

        override fun fixes(): Flow<LocationFix> = if (hasProvider) {
            channelFlow {
                val feed = launch { fixes.collect(::send) }
                ended.await()
                feed.cancel()
            }
        } else {
            emptyFlow()
        }
    }

    private class FakeService : FollowServiceStarter {
        var running = false
        var refuses = false
        var lastSessionId: Long? = null
        var duringStart: (() -> Unit)? = null

        override fun start(sessionId: Long): Boolean {
            lastSessionId = sessionId
            duringStart?.invoke()
            if (refuses) return false
            running = true
            return true
        }

        override fun stop() {
            running = false
        }
    }

    private fun TestScope.keptTrails(vararg hikeIds: String = arrayOf("hike-1")): WatchTrailRepository =
        kept(hikeIds.map { watchTrail(hikeId = it) })

    private fun TestScope.kept(trails: List<WatchTrail>): WatchTrailRepository {
        val repository = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        trails.forEach { trail ->
            val payload = checkNotNull(WatchLinkCodec.encodeTrail(trail))
            repository.receive(WearableMessage("phone", WatchLinkPaths.TRAIL, payload))
        }
        runCurrent()
        return repository
    }

    private fun TestScope.controller(trails: WatchTrailRepository) = TrailFollowController(
        trails = trails,
        location = location,
        tapper = {
            taps += it
            onTap()
        },
        service = service,
        junctionWarnings = { warnings },
        clock = HikeClock(clock),
        scope = backgroundScope
    )

    private fun walkTo(metersNorth: Double, course: Double = NORTH, afterMillis: Long = STEP_MILLIS) {
        clock.set(clock.now().plusMillis(afterMillis))
        location.fixes.tryEmit(
            LocationFix(
                latitude = 46.0 + metersNorth / METERS_PER_DEGREE,
                longitude = 8.0,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                courseDegrees = course,
                speedMps = 1.4
            )
        )
    }

    /** One fix of a walk: how far north of the trailhead, the hiker's course, and the time since the last. */
    private data class Step(val north: Double, val course: Double = NORTH, val afterMillis: Long = STEP_MILLIS)

    /** What a follow showed after each fix, and every junction it tapped for. */
    private data class Followed(val readings: List<WatchFollowReading>, val taps: List<JunctionCue>)

    private fun northward(from: Int, to: Int): List<Step> = (from..to step 10).map { Step(it.toDouble()) }

    /** Follows the kept trail afresh along [steps], opening the app after each fix numbered in [openings]. */
    private fun TestScope.follow(
        controller: TrailFollowController,
        steps: List<Step>,
        openings: Iterable<Int> = emptyList()
    ): Followed {
        taps.clear()
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        val readings = steps.mapIndexed { index, step ->
            walkTo(step.north, step.course, step.afterMillis)
            runCurrent()
            if (index in openings) controller.onAppForegrounded()
            checkNotNull(controller.state.value).reading
        }
        return Followed(readings, taps.toList())
    }

    /** The map moves the hiker by itself: a fix that changes no figure does not redraw the screen's figures. */
    @Test
    fun theHikersPositionIsToldApartFromTheFiguresAndEndsWithTheFollow() = runTest {
        val controller = controller(keptTrails())
        assertThat(controller.position.value).isNull()

        follow(controller, northward(from = 0, to = 200))
        val position = checkNotNull(controller.position.value)
        assertThat(position.coordinate.latitude).isWithin(1e-9).of(46.0 + 200.0 / METERS_PER_DEGREE)
        assertThat(position.fixEpochMillis).isEqualTo(clock.now().toEpochMilli())

        controller.stop()
        runCurrent()
        assertThat(controller.position.value).isNull()
    }

    /** A new position makes a screen take the figures for current again, so they are there before it. */
    @Test
    fun aNewPositionIsNeverToldBeforeWhatWasReadFromIt() = runTest {
        val controller = controller(keptTrails())
        val metersLeft = mutableListOf<Double?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.position.filterNotNull().collect { metersLeft += controller.state.value?.reading?.metersLeft }
        }

        val followed = follow(controller, northward(from = 0, to = 200))

        assertThat(metersLeft).containsExactlyElementsIn(followed.readings.map { it.metersLeft }).inOrder()
    }

    @Test
    fun openingTheAppTenTimesDuringAWalkLeavesTheSameProgress() = runTest {
        val controller = controller(keptTrails())
        val steps = northward(from = 0, to = 2_000)

        val unopened = follow(controller, steps)
        val opened = follow(controller, steps, openings = (1..10).map { it * 18 })

        assertThat(opened.readings.last().coveredFraction).isEqualTo(unopened.readings.last().coveredFraction)
        assertThat(opened).isEqualTo(unopened)
        assertThat(opened.readings.last().hasReachedEnd).isTrue()
    }

    /**
     * The turn is told by a run of fixes against the leg, and credited from the ground walked up to
     * it. The fixes fall on either side of the tip, so only that run can tell the way back.
     */
    @Test
    fun openingTheAppTenTimesAroundTheTurnOfAnOutAndBackLeavesTheSameProgress() = runTest {
        val turn = 1_500
        val controller = controller(
            kept(
                listOf(
                    watchTrail().copy(
                        points = listOf(0, turn, 0).map { GeoCoordinate(46.0 + it / METERS_PER_DEGREE, 8.0) },
                        junctions = listOf(turn - 60.0, turn + 60.0).map {
                            TrailJunction(it, JunctionManeuver.TURN_LEFT, JunctionManeuver.TURN_RIGHT)
                        },
                        lengthMeters = 2.0 * turn
                    )
                )
            )
        )
        val steps = (5..2 * turn step 10).map { walked ->
            if (walked < turn) Step(walked.toDouble()) else Step(2.0 * turn - walked, SOUTH)
        }
        val firstBack = steps.indexOfFirst { it.course == SOUTH }

        val unopened = follow(controller, steps)
        val opened = follow(controller, steps, openings = firstBack - 3..firstBack + 6)

        assertThat(opened.readings.last().coveredFraction).isEqualTo(unopened.readings.last().coveredFraction)
        assertThat(opened).isEqualTo(unopened)
        assertThat(opened.taps).hasSize(4)
        assertThat(opened.readings.last().hasReachedEnd).isTrue()
    }

    @Test
    fun openingTheAppOnTheWayToAJunctionNeitherRepeatsNorSkipsAWarning() = runTest {
        val controller = controller(keptTrails())
        val steps = northward(from = 860, to = 1_050)

        val opened = follow(controller, steps, openings = steps.indices)

        assertThat(opened.taps.map { it.isImminent }).containsExactly(false, true).inOrder()
        assertThat(opened).isEqualTo(follow(controller, steps))
    }

    /** The phone's rule for a lost signal: ground is bridged up to 500 m along the line and no farther. */
    @Test
    fun onlyLocationThatReallyStoppedLeavesAGapWhetherOrNotTheAppWasOpened() = runTest {
        val controller = controller(keptTrails())
        val before = northward(from = 0, to = 500)
        fun lostFor(meters: Int): List<Step> {
            val back = northward(from = 500 + meters, to = 1_500)
            return before + back.first().copy(afterMillis = meters * 1_000L) + back.drop(1)
        }

        for (openings in listOf(emptyList(), listOf(before.lastIndex))) {
            val gap = follow(controller, lostFor(meters = 600), openings).readings.last()
            assertThat(gap.coveredFraction).isWithin(0.001).of(900.0 / 2_000.0)

            val bridged = follow(controller, lostFor(meters = 400), openings).readings.last()
            assertThat(bridged.coveredFraction).isWithin(0.001).of(1_500.0 / 2_000.0)
        }
    }

    @Test
    fun withoutPreciseLocationNothingStarts() = runTest {
        val controller = controller(keptTrails())
        location.precise = false

        assertThat(controller.start("hike-1")).isFalse()
        assertThat(controller.state.value).isNull()
        assertThat(service.running).isFalse()
    }

    @Test
    fun aFixWaitingWhileTheWatchsClockIsPutBackIsStillMatched() = runTest {
        val controller = controller(keptTrails())
        controller.start("hike-1")
        runCurrent()
        val takenAt = clock.monotonicMillis()

        // Stamped as it was delivered, then the paired phone puts the watch's clock back.
        val delivered = clock.now().toEpochMilli()
        clock.set(clock.now().minusSeconds(3_600L))
        location.fixes.tryEmit(
            LocationFix(
                latitude = 46.0,
                longitude = 8.0,
                timestampEpochMillis = delivered,
                horizontalAccuracyMeters = 5.0,
                elapsedRealtimeMillis = takenAt
            )
        )
        runCurrent()

        assertThat(controller.state.value?.reading?.isOnTrail).isTrue()
    }

    @Test
    fun aTrailTheWatchDoesNotKeepCannotBeFollowed() = runTest {
        val controller = controller(keptTrails())

        assertThat(controller.start("other")).isFalse()
        assertThat(service.running).isFalse()
    }

    @Test
    fun followingShowsProgressAndTapsBeforeTheJunction() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)

        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        assertThat(service.running).isTrue()
        assertThat(trails.followingHikeId).isEqualTo("hike-1")

        var at = 0.0
        while (at <= 950.0) {
            walkTo(at)
            runCurrent()
            at += 10.0
        }

        val state = checkNotNull(controller.state.value)
        assertThat(state.reading.isOnTrail).isTrue()
        assertThat(state.reading.metersLeft).isWithin(15.0).of(1_050.0)
        assertThat(taps).isNotEmpty()
        assertThat(state.cue?.cue).isEqualTo(taps.last())

        controller.dismissCue(checkNotNull(state.cue).id)
        assertThat(controller.state.value?.cue).isNull()
    }

    /** The trail's screen goes on naming the next junction: only the warning is the switch's. */
    @Test
    fun withThePhonesSwitchOffNothingTapsAndTheNextJunctionIsStillShown() = runTest {
        warnings.value = false
        val controller = controller(keptTrails())

        val followed = follow(controller, northward(from = 0, to = 1_050))

        assertThat(followed.taps).isEmpty()
        assertThat(controller.state.value?.cue).isNull()
        assertThat(followed.readings[90].nextJunction?.metersAhead).isWithin(15.0).of(100.0)
    }

    @Test
    fun aSwitchTurnedOnDuringTheFollowWarnsOfTheJunctionAhead() = runTest {
        warnings.value = false
        val controller = controller(keptTrails())
        assertThat(follow(controller, northward(from = 0, to = 900)).taps).isEmpty()

        warnings.value = true
        runCurrent()
        walkTo(910.0)
        runCurrent()

        assertThat(taps.map { it.isImminent }).containsExactly(false)
        assertThat(controller.state.value?.cue?.cue).isEqualTo(taps.single())
    }

    @Test
    fun aSwitchTurnedOffDuringTheFollowTakesTheWarningAwayAndTapsNoMore() = runTest {
        val controller = controller(keptTrails())
        warned(controller)

        warnings.value = false
        runCurrent()
        assertThat(controller.state.value?.cue).isNull()

        taps.clear()
        for (step in northward(from = 960, to = 1_050)) {
            walkTo(step.north)
            runCurrent()
        }
        assertThat(taps).isEmpty()
        assertThat(controller.state.value?.reading?.isOnTrail).isTrue()
    }

    /** The switch, a stop and the end of the follow wait their turn, so none is overtaken by a tap it rules out. */
    @Test
    fun nothingComesBetweenRaisingAWarningAndItsTap() = runTest {
        val controller = controller(keptTrails())
        var whileTapping: Thread.State? = null
        onTap = {
            // Takes the same turn as the switch does, from another thread.
            val other = thread { controller.onAppForegrounded() }
            while (other.state != Thread.State.BLOCKED && other.state != Thread.State.TERMINATED) Thread.onSpinWait()
            whileTapping = other.state
        }

        warned(controller)

        assertThat(whileTapping).isEqualTo(Thread.State.BLOCKED)
    }

    @Test
    fun theSwitchIsListenedToOnlyWhileFollowing() = runTest {
        val controller = controller(keptTrails())
        assertThat(warnings.subscriptionCount.value).isEqualTo(0)

        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        assertThat(warnings.subscriptionCount.value).isEqualTo(1)

        controller.stop()
        runCurrent()
        assertThat(warnings.subscriptionCount.value).isEqualTo(0)
    }

    /** A warning is over when its time is, whether or not a screen shows it. */
    @Test
    fun aJunctionWarningEndsByItself() = runTest {
        val controller = controller(keptTrails())
        val raised = warned(controller)

        advanceTimeBy(TrailFollowController.CUE_SHOWN_MILLIS - 1)
        runCurrent()
        assertThat(controller.state.value?.cue).isEqualTo(raised)

        advanceTimeBy(1)
        runCurrent()
        assertThat(controller.state.value?.cue).isNull()
    }

    /** The wrist is down and the watch asleep between two fixes, so nothing but the clock counted. */
    @Test
    fun aJunctionWarningSleptThroughIsGoneAtTheNextFix() = runTest {
        val controller = controller(keptTrails())
        warned(controller)

        clock.advanceMonotonicBy(Duration.ofMillis(TrailFollowController.CUE_SHOWN_MILLIS))
        walkTo(960.0)
        runCurrent()

        assertThat(controller.state.value?.cue).isNull()
    }

    /** Read 29 s late, the turn is as far ahead as it said for a second more, however soon the next fix comes. */
    @Test
    fun aWarningIsNotKeptByTheNextFixOnceItsOwnIsTooOld() = runTest {
        val controller = controller(keptTrails())
        val raised = warnedLate(controller)

        clock.advanceBy(Duration.ofSeconds(1))
        fixAt(890.0, secondsAgo = 0)
        runCurrent()
        assertThat(controller.state.value?.cue).isEqualTo(raised)

        clock.advanceBy(Duration.ofSeconds(1))
        fixAt(895.0, secondsAgo = 0)
        runCurrent()
        assertThat(controller.state.value?.cue).isNull()
        assertThat(taps).hasSize(1)
    }

    @Test
    fun aWarningEndsByItselfOnceItsFixIsTooOld() = runTest {
        val controller = controller(keptTrails())
        val raised = warnedLate(controller)

        advanceTimeBy(1_000)
        runCurrent()
        assertThat(controller.state.value?.cue).isEqualTo(raised)

        advanceTimeBy(1)
        runCurrent()
        assertThat(controller.state.value?.cue).isNull()
    }

    /** Fixes are matched against the line the follow began with, so the map has to show that one. */
    @Test
    fun aNewerCopyOfTheTrailLeavesTheFollowedOneAsItWas() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        assertThat(controller.trail.value).isNull()
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()

        val newer = watchTrail().copy(title = "Redrawn", sentAtEpochMillis = watchTrail().sentAtEpochMillis + 1)
        val payload = checkNotNull(WatchLinkCodec.encodeTrail(newer, isRefresh = true))
        trails.receive(WearableMessage("phone", WatchLinkPaths.TRAIL, payload))
        runCurrent()

        assertThat(trails.shelf.value?.trail("hike-1")?.title).isEqualTo("Redrawn")
        assertThat(controller.trail.value?.title).isEqualTo(watchTrail().title)
        controller.stop()
        assertThat(controller.trail.value).isNull()
    }

    private fun fixAt(metersNorth: Double, secondsAgo: Long) {
        location.fixes.tryEmit(
            LocationFix(
                latitude = 46.0 + metersNorth / METERS_PER_DEGREE,
                longitude = 8.0,
                timestampEpochMillis = 0L,
                horizontalAccuracyMeters = 5.0,
                courseDegrees = NORTH,
                speedMps = 1.4,
                elapsedRealtimeMillis = clock.monotonicMillis() - Duration.ofSeconds(secondsAgo).toMillis()
            )
        )
    }

    /** Warned of the junction by a fix that came 29 s after it was taken. */
    private fun TestScope.warnedLate(controller: TrailFollowController): ShownJunctionCue {
        assertThat(follow(controller, northward(from = 0, to = 800)).taps).isEmpty()
        clock.advanceBy(Duration.ofSeconds(60))
        fixAt(870.0, secondsAgo = 29)
        runCurrent()
        return checkNotNull(controller.state.value?.cue)
    }

    /** Walks up to the junction until the follow warns of it. */
    private fun TestScope.warned(controller: TrailFollowController): ShownJunctionCue {
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        var at = 0.0
        while (controller.state.value?.cue == null && at <= 950.0) {
            walkTo(at)
            runCurrent()
            at += 10.0
        }
        return checkNotNull(controller.state.value?.cue)
    }

    @Test
    fun reachingTheEndLetsGoOfLocationAndTheService() = runTest {
        val controller = controller(keptTrails())
        controller.start("hike-1")
        runCurrent()

        var at = 0.0
        while (at <= 2_000.0) {
            walkTo(at)
            runCurrent()
            at += 10.0
        }

        assertThat(controller.state.value?.reading?.hasReachedEnd).isTrue()
        assertThat(service.running).isFalse()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
    }

    @Test
    fun removingTheFollowedTrailStopsFollowing() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        controller.start("hike-1")
        runCurrent()

        trails.remove("hike-1")
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(service.running).isFalse()
        assertThat(trails.followingHikeId).isNull()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
    }

    @Test
    fun stoppingLetsGoOfLocation() = runTest {
        val controller = controller(keptTrails())
        controller.start("hike-1")
        runCurrent()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)

        controller.stop()
        runCurrent()

        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
        assertThat(service.running).isFalse()
    }

    @Test
    fun removingAnEarlierTrailLeavesTheFollowThatReplacedItRunning() = runTest {
        val trails = keptTrails("hike-1", "hike-2")
        val controller = controller(trails)
        controller.start("hike-1")
        runCurrent()
        controller.start("hike-2")
        runCurrent()

        trails.remove("hike-1")
        runCurrent()

        assertThat(controller.state.value?.hikeId).isEqualTo("hike-2")
        assertThat(service.running).isTrue()
        assertThat(trails.followingHikeId).isEqualTo("hike-2")
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)
    }

    @Test
    fun fixesThatEndByThemselvesEndTheFollow() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        location.hasProvider = false

        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(service.running).isFalse()
        assertThat(trails.followingHikeId).isNull()
    }

    @Test
    fun withLocationOffNothingStartsAndTheTrailSaysWhyUntilAnotherTapFollowsItOnceItIsOn() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        location.isOn = false

        assertThat(controller.start("hike-1")).isFalse()
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.locationLostHikeId.value).isEqualTo("hike-1")
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isNull()
        assertThat(service.lastSessionId).isNull()

        location.isOn = true
        runCurrent()
        assertThat(controller.state.value).isNull()

        assertThat(controller.start("hike-1")).isTrue()
        assertThat(controller.locationLostHikeId.value).isNull()
        assertThat(controller.state.value?.hikeId).isEqualTo("hike-1")
    }

    @Test
    fun locationSwitchedOffEndsTheFollowAndItsTrailSaysWhyWithoutFollowingAgainByItself() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        controller.start("hike-1")
        runCurrent()
        walkTo(0.0)
        runCurrent()

        location.isOn = false
        location.ended.complete(Unit)
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.locationLostHikeId.value).isEqualTo("hike-1")
        assertThat(service.running).isFalse()
        assertThat(trails.followingHikeId).isNull()

        location.isOn = true
        runCurrent()
        assertThat(controller.state.value).isNull()
        assertThat(service.running).isFalse()
    }

    @Test
    fun whyATrailIsNotFollowedIsForgottenWithTheTrail() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        location.isOn = false
        controller.start("hike-1")
        runCurrent()

        trails.remove("hike-1")
        runCurrent()

        assertThat(controller.locationLostHikeId.value).isNull()
    }

    @Test
    fun immediateServiceRefusalLeavesNothingRunningOrPinnedAndAllowsRetry() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        service.refuses = true

        assertThat(controller.start("hike-1")).isFalse()
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-1")
        assertThat(trails.followingHikeId).isNull()
        assertThat(service.running).isFalse()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
        assertThat(taps).isEmpty()

        service.refuses = false
        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()

        assertThat(controller.state.value?.hikeId).isEqualTo("hike-1")
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isEqualTo("hike-1")
        assertThat(service.running).isTrue()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)
    }

    @Test
    fun lateServiceRefusalStopsTheRefusedFollowAndDoesNotStopANewerFollow() = runTest {
        val trails = keptTrails("hike-1", "hike-2")
        val controller = controller(trails)

        assertThat(controller.start("hike-1")).isTrue()
        runCurrent()
        val firstSessionId = checkNotNull(service.lastSessionId)

        assertThat(controller.start("hike-2")).isTrue()
        runCurrent()
        val secondSessionId = checkNotNull(service.lastSessionId)

        // A late refusal from the first follow's start leaves the newer follow untouched.
        controller.onServiceRefused(firstSessionId)
        runCurrent()

        assertThat(controller.state.value?.hikeId).isEqualTo("hike-2")
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isEqualTo("hike-2")
        assertThat(service.running).isTrue()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(1)

        // A late refusal matching the active follow ends it and reports the refusal.
        controller.onServiceRefused(secondSessionId)
        runCurrent()

        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-2")
        assertThat(trails.followingHikeId).isNull()
        assertThat(service.running).isFalse()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
    }

    @Test
    fun aLateRefusalIsReportedEvenAfterTheFixesEndedTheFollow() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        location.hasProvider = false

        assertThat(controller.start("hike-1")).isTrue()
        val sessionId = checkNotNull(service.lastSessionId)
        runCurrent()
        assertThat(controller.state.value).isNull()

        controller.onServiceRefused(sessionId)

        assertThat(controller.serviceRefusedHikeId.value).isEqualTo("hike-1")
        assertThat(trails.followingHikeId).isNull()
        assertThat(service.running).isFalse()
    }

    @Test
    fun aRefusalAfterTheServiceEnteredTheForegroundIsNotReportedOnceTheFollowEnded() = runTest {
        val controller = controller(keptTrails())
        location.hasProvider = false

        assertThat(controller.start("hike-1")).isTrue()
        val sessionId = checkNotNull(service.lastSessionId)
        controller.onServicePromoted(sessionId)
        runCurrent()

        controller.onServiceRefused(sessionId)

        assertThat(controller.serviceRefusedHikeId.value).isNull()
    }

    @Test
    fun aTrailRemovedWhileTheServiceStartsIsNeitherFollowedNorPinned() = runTest {
        val trails = keptTrails()
        val controller = controller(trails)
        service.duringStart = {
            backgroundScope.launch { trails.remove("hike-1") }
            runCurrent()
        }

        assertThat(controller.start("hike-1")).isFalse()
        service.duringStart = null
        runCurrent()

        assertThat(trails.shelf.value?.trail("hike-1")).isNull()
        assertThat(controller.state.value).isNull()
        assertThat(controller.serviceRefusedHikeId.value).isNull()
        assertThat(trails.followingHikeId).isNull()
        assertThat(service.running).isFalse()
        assertThat(location.fixes.subscriptionCount.value).isEqualTo(0)
    }

    private companion object {
        const val START = 1_700_000_000_000L
        const val STEP_MILLIS = 7_000L
        const val NORTH = 0.0
        const val SOUTH = 180.0
    }
}
