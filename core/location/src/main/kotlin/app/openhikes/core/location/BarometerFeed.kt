package app.openhikes.core.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Injectable barometric relative-altitude feed used to smooth recording elevation profiles
 * without blocking recording when a device lacks a pressure sensor.
 */
interface BarometerFeed {
    val isAvailable: Boolean
    val relativeAltitudeMeters: StateFlow<Double?>

    fun start()

    fun stop()
}

/**
 * Android [Sensor.TYPE_PRESSURE] implementation emitting relative altitude deltas in metres
 * referenced to the first reading after [start].
 */
@Singleton
internal class AndroidBarometerFeed @Inject constructor(@ApplicationContext context: Context) : BarometerFeed {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val pressureSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private val altitudeFlow = MutableStateFlow<Double?>(null)

    @Volatile
    private var baselineAltitudeMeters: Double? = null

    @Volatile
    private var isListening: Boolean = false

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val pressureHpa = event.values.firstOrNull()
            if (pressureHpa != null && pressureHpa.isFinite() && pressureHpa > 0f) {
                val absoluteAltitude = SensorManager.getAltitude(
                    SensorManager.PRESSURE_STANDARD_ATMOSPHERE,
                    pressureHpa
                ).toDouble()
                if (absoluteAltitude.isFinite()) {
                    val baseline = baselineAltitudeMeters ?: absoluteAltitude.also { baselineAltitudeMeters = it }
                    altitudeFlow.value = absoluteAltitude - baseline
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override val isAvailable: Boolean
        get() = pressureSensor != null

    override val relativeAltitudeMeters: StateFlow<Double?> = altitudeFlow.asStateFlow()

    override fun start() {
        val manager = sensorManager ?: return
        val sensor = pressureSensor ?: return
        stop()
        baselineAltitudeMeters = null
        altitudeFlow.value = null
        isListening = manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    override fun stop() {
        if (isListening) {
            sensorManager?.unregisterListener(listener)
            isListening = false
        }
        baselineAltitudeMeters = null
        altitudeFlow.value = null
    }
}
