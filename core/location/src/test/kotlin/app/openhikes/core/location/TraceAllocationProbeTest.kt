package app.openhikes.core.location

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.RecordingPointFlags
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.testing.EnglishRecordingTitleWords
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TraceAllocationProbeTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun unchangedAndAppendedPublishesReuseSealedChunksAcrossSmallAndLargeTraces() {
        for (count in listOf(SMALL_TRACE_POINTS, LARGE_TRACE_POINTS)) {
            for (matchingOn in listOf(false, true)) {
                verifyReuse(count = count, matchingOn = matchingOn)
            }
        }
    }

    private fun verifyReuse(count: Int, matchingOn: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
        try {
            val (runtime, matcher) = seed(count, matchingOn, scope)
            val initial = runtime.traceFlow.value
            assertThat(initial.sealedChunks).isNotEmpty()

            // Unchanged publishes reuse the exact same trace snapshot instance.
            repeat(UNCHANGED_PUBLISH_COUNT) {
                runtime.publishSnapshots()
                assertThat(runtime.traceFlow.value).isSameInstanceAs(initial)
            }

            // Ordinary appends share the sealed chunks list until the next chunk seals.
            val nextPoint = pointAt(count)
            runtime.appendTracePoint(nextPoint.toRouteCoordinate())
            matcher.onAcceptedPoint(nextPoint, distanceDeltaMeters = STEP_METERS)
            runtime.publishSnapshots()

            val afterAppend = runtime.traceFlow.value
            assertThat(afterAppend.pointCount).isEqualTo(initial.pointCount + 1)
            assertThat(afterAppend.sealedChunks).isSameInstanceAs(initial.sealedChunks)
            assertThat(afterAppend.sealedRevision).isEqualTo(initial.sealedRevision)
        } finally {
            scope.cancel()
        }
    }

    private fun seed(
        count: Int,
        matchingOn: Boolean,
        scope: CoroutineScope
    ): Pair<RecordingSessionRuntime, RecordingLiveTrailMatcher> {
        val clock = TestClock()
        val graph = json.decodeFromString(TrailGraph.serializer(), TestFixtures.thumseeRidgePathGraphJson())
        val provider = if (matchingOn) {
            FakeTrailGraphProvider(graph = graph, isAvailable = true)
        } else {
            FakeTrailGraphProvider(isAvailable = false)
        }
        val runtime = RecordingSessionRuntime(
            clock = clock,
            locationFeed = LocalFakeLocationFeed(),
            motionFeed = LocalFakeMotionFeed(),
            barometerFeed = LocalFakeBarometerFeed(),
            notificationController = LiveUpdateNotificationController(
                builder = RecordingNotificationBuilder(ApplicationProvider.getApplicationContext()),
                poster = LocalFakeNotificationPoster(),
                clock = clock
            ),
            serviceBridge = LocalFakeServiceBridge()
        )
        runtime.stateFlow.value = runtime.stateFlow.value.copy(
            phase = RecordingPhase.RECORDING,
            sessionId = UUID.randomUUID().toString()
        )
        val matcher = RecordingLiveTrailMatcher(
            runtime = runtime,
            engineMutex = Mutex(),
            trailGraphProvider = provider,
            distanceEvidenceSource = LocalFakeDistanceEvidenceSource(),
            scope = scope,
            defaultDispatcher = UnconfinedTestDispatcher(),
            titleWords = EnglishRecordingTitleWords
        )
        runtime.displayedTraceProvider = { hikeId, tintHex ->
            matcher.displayedTraceSnapshot(hikeId, tintHex)
        }
        val points = List(count) { pointAt(it) }
        runtime.rebuildLiveState(points)
        matcher.rebuildFromNormalized(points)
        runtime.publishSnapshots()
        return runtime to matcher
    }

    private fun pointAt(index: Int): RecordingPoint = RecordingPoint(
        latitude = BASE_LATITUDE + index * LATITUDE_STEP,
        longitude = BASE_LONGITUDE,
        timestampEpochMillis = BASE_EPOCH_MILLIS + index * FIX_INTERVAL_MILLIS,
        horizontalAccuracyMeters = ACCURACY_METERS,
        elevationMeters = BASE_ELEVATION_METERS + index * ELEVATION_STEP_METERS,
        flags = RecordingPointFlags.NONE
    )

    companion object {
        private const val SMALL_TRACE_POINTS = 300
        private const val LARGE_TRACE_POINTS = 2_000
        private const val UNCHANGED_PUBLISH_COUNT = 25
        private const val STEP_METERS = 11.1
        private const val BASE_LATITUDE = 47.71760
        private const val LATITUDE_STEP = 0.0001
        private const val BASE_LONGITUDE = 12.83170
        private const val BASE_EPOCH_MILLIS = 1_700_000_000_000L
        private const val FIX_INTERVAL_MILLIS = 5_000L
        private const val ACCURACY_METERS = 4.0
        private const val BASE_ELEVATION_METERS = 540.0
        private const val ELEVATION_STEP_METERS = 0.1
    }
}
