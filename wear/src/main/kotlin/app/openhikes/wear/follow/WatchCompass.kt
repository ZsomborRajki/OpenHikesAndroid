package app.openhikes.wear.follow

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Which way the watch points, for the heading on a trail's map. */
interface WatchCompass {
    /** Degrees from magnetic north to the top of the screen, while collected; nothing without a compass. */
    fun magneticHeadings(): Flow<Double>

    /** How far true north, which the map is drawn to, lies from magnetic north [at] a place. */
    fun declinationDegrees(at: GeoCoordinate, epochMillis: Long): Double
}

/**
 * The watch's rotation-vector sensor, read as the phone's map reads its own: turned with the screen,
 * and let through only once it has moved by [MINIMUM_CHANGE_DEGREES], so an arm at rest redraws
 * nothing. It runs only while the map is on screen and lit.
 */
class SensorWatchCompass @Inject constructor(@ApplicationContext context: Context) : WatchCompass {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val displayManager: DisplayManager? = context.getSystemService(DisplayManager::class.java)

    override fun magneticHeadings(): Flow<Double> = callbackFlow {
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = HeadingListener(::displayRotation) { heading -> trySend(heading) }
        if (sensor != null) sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        awaitClose { sensorManager?.unregisterListener(listener) }
    }.conflate()

    override fun declinationDegrees(at: GeoCoordinate, epochMillis: Long): Double =
        GeomagneticField(at.latitude.toFloat(), at.longitude.toFloat(), 0f, epochMillis).declination.toDouble()

    private fun displayRotation(): Int =
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0

    private class HeadingListener(private val displayRotation: () -> Int, private val onHeading: (Double) -> Unit) :
        SensorEventListener {
        private val rotation = FloatArray(MATRIX_SIZE)
        private val turned = FloatArray(MATRIX_SIZE)
        private val orientation = FloatArray(ORIENTATION_SIZE)
        private var last: Double? = null

        override fun onSensorChanged(event: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            // A watch worn on the other wrist turns its screen round.
            val (axisX, axisY) = when (displayRotation()) {
                Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
            }
            SensorManager.remapCoordinateSystem(rotation, axisX, axisY, turned)
            SensorManager.getOrientation(turned, orientation)
            val heading = HikerPosition.normalizeHeading(Math.toDegrees(orientation[0].toDouble())) ?: return
            val previous = last
            if (previous == null || HikerPosition.headingDelta(previous, heading) >= MINIMUM_CHANGE_DEGREES) {
                last = heading
                onHeading(heading)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private companion object {
        const val MINIMUM_CHANGE_DEGREES = 3.0
        const val MATRIX_SIZE = 9
        const val ORIENTATION_SIZE = 3
    }
}
