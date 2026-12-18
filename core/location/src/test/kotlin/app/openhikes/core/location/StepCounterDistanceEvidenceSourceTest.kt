package app.openhikes.core.location

import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StepCounterDistanceEvidenceSourceTest {
    private val clock = TestClock()
    private val sensor = FakeStepCountSensor(clock)

    @Test
    fun listensOnlyWhileCollectingAndStopsForAPauseAndTheEnd() = runTest {
        val source = StepCounterDistanceEvidenceSource(sensor, clock, UnconfinedTestDispatcher(testScheduler))

        source.track("a", collecting = false)
        assertThat(sensor.isListening).isFalse()
        source.track("a", collecting = true)
        assertThat(sensor.isListening).isTrue()
        source.track("a", collecting = true)
        assertThat(sensor.startCount).isEqualTo(1)
        source.track("a", collecting = false)
        assertThat(sensor.isListening).isFalse()
        source.track("a", collecting = true)
        source.track(null, collecting = false)
        assertThat(sensor.isListening).isFalse()
        assertThat(sensor.startCount).isEqualTo(2)
        assertThat(sensor.stopCount).isEqualTo(2)
    }

    @Test
    fun answersOnlyForTheSessionItIsFollowing() = runTest {
        val source = StepCounterDistanceEvidenceSource(sensor, clock, UnconfinedTestDispatcher(testScheduler))
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isNotEmpty()
        assertThat(source.gapDistances("b", points, listOf(points.size - 1))).isEmpty()

        source.track("b", collecting = false)
        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
        assertThat(source.gapDistances("b", points, listOf(points.size - 1))).isEmpty()
    }

    @Test
    fun aPhoneWithoutACounterGivesNothing() = runTest {
        sensor.isAvailable = false
        val source = StepCounterDistanceEvidenceSource(sensor, clock, UnconfinedTestDispatcher(testScheduler))
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
    }

    /** A dense 25-leg walk then a 130 s leg 178 m north, with a reading at every fix and every 10 s. */
    private fun walkWithSteps(source: StepCounterDistanceEvidenceSource, sessionId: String): List<RecordingPoint> {
        source.track(sessionId, collecting = true)
        var steps = 1_000L
        val points = ArrayList<RecordingPoint>()
        for (index in 0..25) {
            if (index > 0) {
                clock.advanceBy(Duration.ofSeconds(10))
                steps += 18
            }
            sensor.emit(steps)
            points.add(point(47.715 + index * 0.00012))
        }
        repeat(13) {
            clock.advanceBy(Duration.ofSeconds(10))
            steps += 26
            sensor.emit(steps)
        }
        points.add(point(47.7196))
        return points
    }

    private fun point(latitude: Double) = RecordingPoint(
        latitude = latitude,
        longitude = 12.8317,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 5.0
    )
}
