package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecordingLiveTrailMatcherTest {
    @Test
    fun loadGraphForSaveSplitsPausedRunsSoPausedTransfersDoNotSweepAcrossGaps() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val runtime = RecordingSessionRuntime(
            clock = HikeClock(TestClock()),
            locationFeed = LocalFakeLocationFeed(),
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = TestClock()
            ),
            serviceBridge = LocalFakeServiceBridge()
        )
        val recordedRuns = mutableListOf<List<List<GeoCoordinate>>>()
        val provider = object : TrailGraphProvider {
            override suspend fun assembledGraph(covering: List<GeoCoordinate>) = error("unexpected network assembly")

            override suspend fun cachedGraphOnlyForRuns(
                runs: List<List<GeoCoordinate>>,
                marginMeters: Double
            ): TrailGraph? {
                recordedRuns += runs
                return null
            }
        }
        val matcher = RecordingLiveTrailMatcher(
            runtime = runtime,
            engineMutex = Mutex(),
            trailGraphProvider = provider,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            scope = scope,
            defaultDispatcher = dispatcher,
            titleWords = EnglishRecordingTitleWords
        )
        val points = listOf(
            RecordingPoint(47.7000, 10.0000, 1_000L, 5.0),
            RecordingPoint(47.7010, 10.0000, 2_000L, 5.0),
            RecordingPoint(47.7000, 13.0000, 3_000L, 5.0, flags = RecordingPointFlags.RESUMED),
            RecordingPoint(47.7010, 13.0000, 4_000L, 5.0)
        )

        matcher.loadGraphForSave(points)

        assertThat(recordedRuns).hasSize(1)
        assertThat(recordedRuns.single()).containsExactly(
            listOf(GeoCoordinate(47.7000, 10.0000), GeoCoordinate(47.7010, 10.0000)),
            listOf(GeoCoordinate(47.7000, 13.0000), GeoCoordinate(47.7010, 13.0000))
        ).inOrder()
        scope.cancel()
    }

    @Test
    fun loadGraphForSaveKeepsALoneFixAfterAResumeSoItsRegionIsRead() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val runtime = RecordingSessionRuntime(
            clock = HikeClock(TestClock()),
            locationFeed = LocalFakeLocationFeed(),
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = TestClock()
            ),
            serviceBridge = LocalFakeServiceBridge()
        )
        val recordedRuns = mutableListOf<List<List<GeoCoordinate>>>()
        val provider = object : TrailGraphProvider {
            override suspend fun assembledGraph(covering: List<GeoCoordinate>) = error("unexpected network assembly")

            override suspend fun cachedGraphOnlyForRuns(
                runs: List<List<GeoCoordinate>>,
                marginMeters: Double
            ): TrailGraph? {
                recordedRuns += runs
                return null
            }
        }
        val matcher = RecordingLiveTrailMatcher(
            runtime = runtime,
            engineMutex = Mutex(),
            trailGraphProvider = provider,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            scope = scope,
            defaultDispatcher = dispatcher,
            titleWords = EnglishRecordingTitleWords
        )
        val points = listOf(
            RecordingPoint(47.7000, 10.0000, 1_000L, 5.0),
            RecordingPoint(47.7010, 10.0000, 2_000L, 5.0),
            RecordingPoint(47.7000, 13.0000, 3_000L, 5.0, flags = RecordingPointFlags.RESUMED)
        )

        matcher.loadGraphForSave(points)

        assertThat(recordedRuns.single()).containsExactly(
            listOf(GeoCoordinate(47.7000, 10.0000), GeoCoordinate(47.7010, 10.0000)),
            listOf(GeoCoordinate(47.7000, 13.0000))
        ).inOrder()
        scope.cancel()
    }
}
