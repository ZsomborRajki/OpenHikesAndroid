package app.openhikes.wear.follow

import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.LocationFix
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.testing.TestClock
import app.openhikes.wear.trail.InMemoryWatchTrailStore
import app.openhikes.wear.trail.METERS_PER_DEGREE
import app.openhikes.wear.trail.WatchTrailRepository
import app.openhikes.wear.trail.watchTrail
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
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

    private class FakeLocation : WatchLocationSource {
        var precise = true
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

        override fun hasPreciseLocation(): Boolean = precise

        override fun fixes(): Flow<LocationFix> = fixes
    }

    private class FakeService : FollowServiceStarter {
        var running = false

        override fun start() {
            running = true
        }

        override fun stop() {
            running = false
        }
    }

    private suspend fun TestScope.keptTrails(): WatchTrailRepository {
        val repository = WatchTrailRepository(link, InMemoryWatchTrailStore(), clock, backgroundScope)
        repository.receive(
            WearableMessage("phone", WatchLinkPaths.TRAIL, checkNotNull(WatchLinkCodec.encodeTrail(watchTrail())))
        )
        runCurrent()
        return repository
    }

    private fun TestScope.controller(trails: WatchTrailRepository) =
        TrailFollowController(trails, location, { taps += it }, service, clock, backgroundScope)

    private fun walkTo(metersNorth: Double) {
        clock.set(clock.now().plusMillis(STEP_MILLIS))
        location.fixes.tryEmit(
            LocationFix(
                latitude = 46.0 + metersNorth / METERS_PER_DEGREE,
                longitude = 8.0,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 5.0,
                courseDegrees = 0.0,
                speedMps = 1.4
            )
        )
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

    private companion object {
        const val START = 1_700_000_000_000L
        const val STEP_MILLIS = 7_000L
    }
}
