package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultRecordingControllerTrailMatchTest {
    private val fixtureJson = Json { ignoreUnknownKeys = true }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun liveTrailMatchingSnapsTraceFusesBarometerAndSavesReversibleAssembly() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            assertThat(harness.barometerFeed.startCount).isEqualTo(1)

            harness.barometerFeed.emitRelativeMeters(0.0)
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[0], harness.clock, elevation = 540.0))

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.barometerFeed.emitRelativeMeters(4.0)
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[1], harness.clock, elevation = 540.0))

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.barometerFeed.emitRelativeMeters(8.0)
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[2], harness.clock, elevation = 540.0))

            assertThat(harness.controller.stats.value.pointCount).isEqualTo(3)
            assertThat(harness.controller.stats.value.currentTrail?.name).isEqualTo("Thumsee Ridge Path")
            assertThat(
                harness.controller.trace.value.points.all { kotlin.math.abs(it.longitude - 12.8317) < 1e-4 }
            ).isTrue()
            assertThat(harness.controller.suggestedTitle()).contains("Thumsee Ridge Path")

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            assertThat(harness.barometerFeed.stopCount).isAtLeast(1)
            assertThat(saved.title).contains("Thumsee Ridge Path")
            assertThat(saved.routeEdit?.isOwedALook).isTrue()
            assertThat(saved.routeEdit?.assembly?.checks?.single()?.kind).isEqualTo(RouteCheck.Kind.SNAPPED)

            val prepared = harness.hikeRepository.lastFinalizedPrepared!!
            assertThat(prepared.rawRoute).hasSize(3)
            assertThat(prepared.rawRoute.last().elevationMeters!!).isGreaterThan(547.0)
        } finally {
            harness.scope.cancel()
        }
    }

    private fun createHarness(dispatcher: kotlinx.coroutines.CoroutineDispatcher): TrailMatchHarness {
        val clock = TestClock()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(tempFolder.newFolder(), clock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val barometerFeed = LocalFakeBarometerFeed()
        val ridgeGraph = fixtureJson.decodeFromString(
            TrailGraph.serializer(),
            TestFixtures.thumseeRidgePathGraphJson()
        )
        val hikeRepository = LocalFakeHikeRepository()
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val controller = DefaultRecordingController(
            clock = clock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = barometerFeed,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = FakeTrailGraphProvider(graph = ridgeGraph, isAvailable = true),
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = LocalFakeUserSettingsRepository(),
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = notificationController,
            serviceBridge = LocalFakeServiceBridge(),
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return TrailMatchHarness(clock, scope, locationFeed, barometerFeed, hikeRepository, controller)
    }

    private data class TrailMatchHarness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val barometerFeed: LocalFakeBarometerFeed,
        val hikeRepository: LocalFakeHikeRepository,
        val controller: DefaultRecordingController
    )

    private fun fixAt(coord: app.openhikes.core.model.GeoCoordinate, clock: TestClock, elevation: Double): LocationFix =
        LocationFix(
            latitude = coord.latitude,
            longitude = coord.longitude,
            timestampEpochMillis = clock.now().toEpochMilli(),
            horizontalAccuracyMeters = 5.0,
            elevationMeters = elevation,
            verticalAccuracyMeters = 3.0,
            speedMps = 1.4
        )
}
