package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.StepCountSample
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.SensorBuilder
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSensorManager
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidStepCountSensorTest {
    private lateinit var app: Application
    private lateinit var shadowSensorManager: ShadowSensorManager
    private val clock = TestClock()
    private val readings = ArrayList<StepCountSample>()
    private val delivered = ArrayList<Long>()
    private val listener = object : StepCountSensor.Listener {
        override fun onReading(sample: StepCountSample) {
            readings += sample
        }

        override fun onDelivered(throughEpochMillis: Long) {
            delivered += throughEpochMillis
        }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowSensorManager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
    }

    @Test
    fun staysOffWithoutActivityRecognitionAccess() {
        addStepCounter()

        assertThat(AndroidStepCountSensor(app, HikeClock(clock)).start(listener)).isFalse()
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    @Test
    fun staysOffOnAPhoneWithoutAStepCounter() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)

        assertThat(AndroidStepCountSensor(app, HikeClock(clock)).start(listener)).isFalse()
    }

    @Test
    fun deliversCumulativeCountsOnTheWallClockAndUnregistersOnStop() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val counter = addStepCounter()
        val sensor = AndroidStepCountSensor(app, HikeClock(clock))

        assertThat(sensor.start(listener)).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        clock.advanceBy(Duration.ofSeconds(30))
        // A batched reading taken 10 s before delivery.
        val takenAt = SystemClock.elapsedRealtimeNanos() - Duration.ofSeconds(10).toNanos()
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(counter, floatArrayOf(4_321f))
                .setTimestamp(takenAt)
                .build()
        )
        // A reading stamped in the future is a broken timestamp, not a count.
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(counter, floatArrayOf(4_400f))
                .setTimestamp(SystemClock.elapsedRealtimeNanos() + Duration.ofMinutes(5).toNanos())
                .build()
        )
        sensor.stop(listener)

        assertThat(readings).containsExactly(
            StepCountSample(epochMillis = clock.now().toEpochMilli() - 10_000, cumulativeSteps = 4_321)
        )
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    @Test
    fun aClockChangedByHandMidRunMovesNoReading() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val counter = addStepCounter()
        val sensor = AndroidStepCountSensor(app, HikeClock(clock))
        val startedAt = clock.now().toEpochMilli()

        assertThat(sensor.start(listener)).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        // The hiker sets the phone's clock an hour back; real time moved on by 20 s.
        clock.advanceBy(Duration.ofHours(-1))
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(counter, floatArrayOf(100f))
                .setTimestamp(SystemClock.elapsedRealtimeNanos())
                .build()
        )

        assertThat(readings).containsExactly(StepCountSample(epochMillis = startedAt + 20_000, cumulativeSteps = 100))
        sensor.stop(listener)
    }

    @Test
    fun aCompletedFlushSaysUpToWhenEveryReadingIsDelivered() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        addStepCounter()
        val sensor = AndroidStepCountSensor(app, HikeClock(clock))
        val startedAt = clock.now().toEpochMilli()
        assertThat(sensor.start(listener)).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(40))

        sensor.stop(listener)
        assertThat(delivered).isEmpty()
        ShadowLooper.idleMainLooper()

        assertThat(delivered).containsExactly(startedAt + 40_000)
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    @Test
    fun everyListenerSharesOneRegistrationThatEndsWithTheLast() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val counter = addStepCounter()
        val sensor = AndroidStepCountSensor(app, HikeClock(clock))
        val other = ArrayList<StepCountSample>()
        val otherListener = object : StepCountSensor.Listener {
            override fun onReading(sample: StepCountSample) {
                other += sample
            }

            override fun onDelivered(throughEpochMillis: Long) = Unit
        }

        assertThat(sensor.start(listener)).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(counter, floatArrayOf(7_000f))
                .setTimestamp(SystemClock.elapsedRealtimeNanos())
                .build()
        )
        // A second listener joins the running counter and first hears the count it holds.
        assertThat(sensor.start(otherListener)).isTrue()
        assertThat(shadowSensorManager.listeners).hasSize(1)
        assertThat(other.map { it.cumulativeSteps }).containsExactly(7_000L)

        sensor.stop(listener)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertThat(shadowSensorManager.listeners).hasSize(1)
        shadowSensorManager.sendSensorEventToListeners(
            SensorEventBuilder.newBuilder(counter, floatArrayOf(7_012f))
                .setTimestamp(SystemClock.elapsedRealtimeNanos())
                .build()
        )
        assertThat(readings.map { it.cumulativeSteps }).containsExactly(7_000L)
        assertThat(other.map { it.cumulativeSteps }).containsExactly(7_000L, 7_012L).inOrder()

        sensor.stop(otherListener)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    private fun addStepCounter(): Sensor {
        val sensor = SensorBuilder.newBuilder().setType(Sensor.TYPE_STEP_COUNTER).build()
        shadowSensorManager.addSensor(sensor)
        return sensor
    }
}
