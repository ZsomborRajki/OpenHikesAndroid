package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteCheck
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeRecordingStartTownSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
            val sessionId = checkNotNull(harness.controller.state.value.sessionId)
            assertThat(harness.controller.suggestedTitleForSession(sessionId)).contains("Thumsee Ridge Path")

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

    @Test
    fun manualPauseAndResumeCarriesBarometricElevationAnchorWhenGpsAltitudeIsLoose() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            harness.controller.start()
            harness.barometerFeed.emitRelativeMeters(0.0)
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[0], harness.clock, elevation = 540.0))

            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.barometerFeed.emitRelativeMeters(4.0)
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[1], harness.clock, elevation = 540.0))

            harness.controller.pause()
            harness.clock.advanceBy(Duration.ofSeconds(30))
            harness.controller.resume()

            // First resumed fix with no GPS altitude carries the ~543.92 m pre-pause anchor;
            // subsequent barometric +3 m rise carries forward to ~546.92 m.
            harness.barometerFeed.emitRelativeMeters(10.0)
            harness.locationFeed.emitFix(
                LocationFix(
                    latitude = TestFixtures.REVIEWABLE_TRACE[2].latitude,
                    longitude = TestFixtures.REVIEWABLE_TRACE[2].longitude,
                    timestampEpochMillis = harness.clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = null,
                    verticalAccuracyMeters = null,
                    speedMps = 1.4
                )
            )
            harness.clock.advanceBy(Duration.ofSeconds(10))
            harness.barometerFeed.emitRelativeMeters(13.0)
            harness.locationFeed.emitFix(
                LocationFix(
                    latitude = 47.71888,
                    longitude = 12.83180,
                    timestampEpochMillis = harness.clock.now().toEpochMilli(),
                    horizontalAccuracyMeters = 5.0,
                    elevationMeters = null,
                    verticalAccuracyMeters = null,
                    speedMps = 1.4
                )
            )

            val saved = harness.controller.stop(customName = null, offeredTitle = null).getOrThrow()
            val firstResumedElevation = saved.route[saved.route.size - 2].elevationMeters
            val climbedResumedElevation = saved.route.last().elevationMeters
            assertThat(firstResumedElevation).isNotNull()
            assertThat(firstResumedElevation!!).isWithin(0.5).of(544.0)
            assertThat(climbedResumedElevation).isNotNull()
            assertThat(climbedResumedElevation!!).isWithin(0.5).of(547.0)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun failedPrefetchRetriesAfterBackoffAndStopsOnceCached() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            var allowPrefetch = false
            harness.trailGraphProvider.prefetchOverride = { _, _ -> allowPrefetch }
            harness.controller.start()

            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[0], harness.clock, elevation = 540.0))
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(9)
            assertThat(harness.trailGraphProvider.prefetchCalls.all { (_, speculative) -> speculative }).isTrue()

            // Within the 10 s initial backoff window, failed squares are not spammed.
            harness.clock.advanceBy(Duration.ofSeconds(5))
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[1], harness.clock, elevation = 542.0))
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(9)

            // After backoff expires and connectivity returns, failed squares retry and cache.
            harness.clock.advanceBy(Duration.ofSeconds(6))
            allowPrefetch = true
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[2], harness.clock, elevation = 544.0))
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(18)

            // Once cached, subsequent fixes in the same square do not refetch.
            harness.clock.advanceBy(Duration.ofSeconds(120))
            harness.locationFeed.emitFix(
                fixAt(
                    app.openhikes.core.model.GeoCoordinate(47.71885, 12.83180),
                    harness.clock,
                    elevation = 546.0
                )
            )
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(18)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun cancelledPrefetchOnPauseRetriesImmediatelyAfterResume() = runTest {
        val harness = createHarness(UnconfinedTestDispatcher(testScheduler))
        try {
            val firstSquareGate = CompletableDeferred<Unit>()
            var shouldBlock = true
            harness.trailGraphProvider.prefetchOverride = { _, _ ->
                if (shouldBlock) firstSquareGate.await()
                true
            }
            harness.controller.start()
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[0], harness.clock, elevation = 540.0))
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(1)

            // Pause cancels the suspended prefetch without applying failure backoff.
            harness.controller.pause()
            shouldBlock = false
            harness.controller.resume()
            harness.clock.advanceBy(Duration.ofSeconds(2))
            harness.locationFeed.emitFix(fixAt(TestFixtures.REVIEWABLE_TRACE[1], harness.clock, elevation = 542.0))
            assertThat(harness.trailGraphProvider.prefetchCalls).hasSize(10)
        } finally {
            harness.scope.cancel()
        }
    }

    @Test
    fun suggestedTitleReadsSynchronizedSnapshotConcurrentlyWithIncomingFixes() = runBlocking {
        Executors.newFixedThreadPool(2).asCoroutineDispatcher().use { pool ->
            val harness = createHarness(pool)
            try {
                harness.controller.start()
                val baseLat = 47.71840
                val writer = launch(pool) {
                    repeat(40) { index ->
                        harness.clock.advanceBy(Duration.ofSeconds(2))
                        harness.locationFeed.emitFix(
                            fixAt(
                                app.openhikes.core.model.GeoCoordinate(baseLat + index * 0.00001, 12.83180),
                                harness.clock,
                                elevation = 540.0 + index * 0.2
                            )
                        )
                    }
                }
                val reader = async(pool) {
                    val sessionId = checkNotNull(harness.controller.state.value.sessionId)
                    List(40) { checkNotNull(harness.controller.suggestedTitleForSession(sessionId)) }
                }
                writer.join()
                val titles = reader.await()
                assertThat(titles).hasSize(40)
                assertThat(titles.all { it.isNotBlank() }).isTrue()
            } finally {
                harness.scope.cancel()
            }
        }
    }

    private fun createHarness(dispatcher: kotlinx.coroutines.CoroutineDispatcher): TrailMatchHarness {
        val clock = TestClock()
        val hikeClock = HikeClock(clock)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val journal = TrackJournal(tempFolder.newFolder(), hikeClock, dispatcher, flushScope = scope)
        val locationFeed = LocalFakeLocationFeed()
        val barometerFeed = LocalFakeBarometerFeed()
        val ridgeGraph = fixtureJson.decodeFromString(
            TrailGraph.serializer(),
            TestFixtures.thumseeRidgePathGraphJson()
        )
        val trailGraphProvider = FakeTrailGraphProvider(graph = ridgeGraph, isAvailable = true)
        val hikeRepository = LocalFakeHikeRepository()
        val notificationController = LiveUpdateNotificationController(
            builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
            poster = LocalFakeNotificationPoster(),
            clock = clock
        )
        val userSettingsRepository = LocalFakeUserSettingsRepository()
        val reminderController = DefaultHikeReminderController(
            notifier = LocalFakeHikeReminderNotifier(),
            userSettingsRepository = userSettingsRepository,
            clock = hikeClock,
            applicationScope = scope
        )
        val controller = DefaultRecordingController(
            clock = hikeClock,
            locationFeed = locationFeed,
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = barometerFeed,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            trailGraphProvider = trailGraphProvider,
            powerMonitor = LocalFakeDevicePowerMonitor(),
            userSettingsRepository = userSettingsRepository,
            hikeRepository = hikeRepository,
            journal = journal,
            notificationController = notificationController,
            outings = OutingOwner(LocalFakeServiceBridge()),
            hikeReminderController = reminderController,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
            titleWords = EnglishRecordingTitleWords,
            startTownSource = FakeRecordingStartTownSource(),
            defaultDispatcher = dispatcher,
            applicationScope = scope
        )
        return TrailMatchHarness(
            clock = clock,
            scope = scope,
            locationFeed = locationFeed,
            barometerFeed = barometerFeed,
            trailGraphProvider = trailGraphProvider,
            hikeRepository = hikeRepository,
            controller = controller
        )
    }

    private data class TrailMatchHarness(
        val clock: TestClock,
        val scope: CoroutineScope,
        val locationFeed: LocalFakeLocationFeed,
        val barometerFeed: LocalFakeBarometerFeed,
        val trailGraphProvider: FakeTrailGraphProvider,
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
