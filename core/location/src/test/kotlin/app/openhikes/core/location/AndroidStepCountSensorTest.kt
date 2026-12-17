package app.openhikes.core.location

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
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

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowSensorManager = Shadows.shadowOf(app.getSystemService(SensorManager::class.java))
    }

    @Test
    fun staysOffWithoutActivityRecognitionAccess() {
        addStepCounter()

        assertThat(AndroidStepCountSensor(app, clock).start { readings += it }).isFalse()
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    @Test
    fun staysOffOnAPhoneWithoutAStepCounter() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)

        assertThat(AndroidStepCountSensor(app, clock).start { readings += it }).isFalse()
    }

    @Test
    fun deliversCumulativeCountsOnTheWallClockAndUnregistersOnStop() {
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val counter = addStepCounter()
        val sensor = AndroidStepCountSensor(app, clock)

        assertThat(sensor.start { readings += it }).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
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
        sensor.stop()

        assertThat(readings).containsExactly(
            StepCountSample(epochMillis = clock.now().toEpochMilli() - 10_000, cumulativeSteps = 4_321)
        )
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertThat(shadowSensorManager.listeners).isEmpty()
    }

    private fun addStepCounter(): Sensor {
        val sensor = SensorBuilder.newBuilder().setType(Sensor.TYPE_STEP_COUNTER).build()
        shadowSensorManager.addSensor(sensor)
        return sensor
    }
}
