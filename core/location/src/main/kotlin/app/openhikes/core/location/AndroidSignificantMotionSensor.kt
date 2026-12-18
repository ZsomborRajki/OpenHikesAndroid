package app.openhikes.core.location

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import app.openhikes.core.common.motion.SignificantMotionSensor
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [SignificantMotionSensor] over [Sensor.TYPE_SIGNIFICANT_MOTION].
 *
 * The sensor is a low-power, one-shot wake-up trigger that needs no permission: it disarms itself
 * each time it fires, so it is armed again from its own callback for as long as the run lasts.
 * Arming a sensor the phone lacks, or one the platform refuses, reports `false` so motion
 * evidence goes without stillness rather than guessing it.
 */
@Singleton
internal class AndroidSignificantMotionSensor @Inject constructor(@ApplicationContext context: Context) :
    SignificantMotionSensor {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val lock = Any()
    private var armed: Trigger? = null

    private inner class Trigger(val sensor: Sensor, val target: SignificantMotionSensor.Listener) :
        TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            if (synchronized(lock) { armed !== this }) return
            target.onMovement()
            if (synchronized(lock) { armed === this }) sensorManager?.requestTriggerSensor(this, sensor)
        }
    }

    override fun start(listener: SignificantMotionSensor.Listener): Boolean {
        val manager = sensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return false
        val next = Trigger(sensor, listener)
        val replaced = synchronized(lock) { armed.also { armed = next } }
        replaced?.let { manager.cancelTriggerSensor(it, it.sensor) }
        val requested = manager.requestTriggerSensor(next, sensor)
        if (!requested) synchronized(lock) { if (armed === next) armed = null }
        return requested
    }

    override fun stop(listener: SignificantMotionSensor.Listener) {
        val stopped = synchronized(lock) {
            armed?.takeIf { it.target === listener }?.also { armed = null }
        } ?: return
        sensorManager?.cancelTriggerSensor(stopped, stopped.sensor)
    }
}
