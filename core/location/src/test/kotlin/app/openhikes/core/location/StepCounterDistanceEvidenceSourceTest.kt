package app.openhikes.core.location

import app.openhikes.core.common.HikeClock
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StepCounterDistanceEvidenceSourceTest {
    private val clock = TestClock()
    private val sensor = FakeStepCountSensor(clock)
    private val access = FakeMotionSensorAccess()
    private val settings = LocalFakeUserSettingsRepository(
        UserSettings(autoPauseEnabled = true, motionDisclosureAcceptedVersion = MotionSensorsDisclosure.CURRENT_VERSION)
    )

    private fun TestScope.source(): StepCounterDistanceEvidenceSource {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        return StepCounterDistanceEvidenceSource(sensor, access, settings, HikeClock(clock), dispatcher, scope)
    }

    @Test
    fun listensOnlyWhileCollectingAndStopsForAPauseAndTheEnd() = runTest {
        val source = source()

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
    fun checksAccessAfreshForEachRecording() = runTest {
        val source = source()

        source.track("a", collecting = true)
        source.track("a", collecting = false)
        source.track("b", collecting = true)

        assertThat(access.refreshCount).isEqualTo(2)
    }

    @Test
    fun answersOnlyForTheSessionItIsFollowing() = runTest {
        val source = source()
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
        val source = source()
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
    }

    @Test
    fun withoutAccessNothingListens() = runTest {
        access.revoke()
        val source = source()
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(sensor.startCount).isEqualTo(0)
        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
    }

    @Test
    fun withAutoPauseOffNothingListens() = runTest {
        settings.setAutoPauseEnabled(false)
        val source = source()
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(sensor.startCount).isEqualTo(0)
        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
    }

    /** A hiker who allowed the sensors when the explanation named Auto-Pause alone. */
    @Test
    fun withoutAgreementToTellingPathsApartNothingListens() = runTest {
        settings.setMotionDisclosureAccepted(1)
        val source = source()
        val points = walkWithSteps(source, sessionId = "a")

        assertThat(sensor.startCount).isEqualTo(0)
        assertThat(source.gapDistances("a", points, listOf(points.size - 1))).isEmpty()
    }

    @Test
    fun agreeingMidRecordingStartsListeningAndTurningAutoPauseOffStopsIt() = runTest {
        settings.setMotionDisclosureAccepted(0)
        val source = source()
        source.track("a", collecting = true)
        assertThat(sensor.isListening).isFalse()

        settings.setMotionDisclosureAccepted(MotionSensorsDisclosure.CURRENT_VERSION)
        assertThat(sensor.isListening).isTrue()
        settings.setAutoPauseEnabled(false)
        assertThat(sensor.isListening).isFalse()
        settings.setAutoPauseEnabled(true)
        assertThat(sensor.isListening).isTrue()
        assertThat(sensor.startCount).isEqualTo(2)
    }

    /** Withdrawn access forgets every count read so far, even once it is granted again. */
    @Test
    fun accessWithdrawnMidRecordingForgetsTheCounts() = runTest {
        val source = source()
        val points = walkWithSteps(source, sessionId = "a")

        access.revoke()
        assertThat(sensor.isListening).isFalse()
        access.grant()
        assertThat(sensor.isListening).isTrue()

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
        // 20 steps every 10 s: two a second, near the walk's 1.8, over 178 m.
        repeat(13) {
            clock.advanceBy(Duration.ofSeconds(10))
            steps += 20
            sensor.emit(steps)
        }
        points.add(point(47.7196))
        return points
    }

    private fun point(latitude: Double) = RecordingPoint(
        latitude = latitude,
        longitude = 12.8317,
        timestampEpochMillis = clock.now().toEpochMilli(),
        horizontalAccuracyMeters = 5.0,
        elevationMeters = 540.0
    )
}
