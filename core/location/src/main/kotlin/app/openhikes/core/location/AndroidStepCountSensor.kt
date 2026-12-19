package app.openhikes.core.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener2
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.StepCountSample
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [StepCountSensor] over [Sensor.TYPE_STEP_COUNTER], one registration shared by every listener.
 *
 * The counter is a low-power hardware sensor: readings are batched for up to
 * [MAXIMUM_REPORT_LATENCY_MICROS] so the phone can sleep, which is safe because a count is
 * cumulative. It needs no foreground activity and keeps counting with the screen off while the
 * location foreground service runs, but it is a non-wake-up sensor: while the phone is suspended
 * its readings wait in the sensor hub and arrive only once something wakes the phone, so the
 * report latency holds only while the phone is awake. Silence from it proves nothing until a
 * [flush] completes, which is how motion evidence confirms a rest.
 *
 * Readings are stamped on the elapsed-realtime clock and moved onto the wall clock the fixes use
 * through the offset between the two taken when the registration starts, so a clock changed by
 * hand mid-run moves no reading (fixes carry GNSS time, and the recorder already refuses fixes
 * that disagree with the wall clock by more than seconds). A reading that would lie in the future
 * is dropped. A completed flush tells listeners up to when their readings are all delivered. A
 * listener that joins a running registration first hears the last count it delivered, the count
 * the counter holds as far as anyone knows.
 *
 * Android 10+ only delivers step counts with [Manifest.permission.ACTIVITY_RECOGNITION], which
 * the hiker grants after the Motion Sensors explanation; without it, [start] refuses and nothing
 * registers.
 */
@Singleton
internal class AndroidStepCountSensor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: OpenHikesClock
) : StepCountSensor {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val lock = Any()
    private var registration: Registration? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** One flush asked of the hardware; flushes complete in the order they were asked. */
    private class Flush(
        val requestedAtEpochMillis: Long,
        var departing: StepCountSensor.Listener?,
        val done: CompletableDeferred<Unit> = CompletableDeferred()
    )

    private inner class Registration : SensorEventListener2 {
        /** Wall-clock time at elapsed-realtime zero, fixed for this registration. */
        val epochAtBootMillis = clock.nowEpochMillis() - SystemClock.elapsedRealtime()
        val listeners = LinkedHashSet<StepCountSensor.Listener>()
        val flushes = ArrayDeque<Flush>()
        var lastReading: StepCountSample? = null

        fun nowEpochMillis(): Long = epochAtBootMillis + SystemClock.elapsedRealtime()

        /** Listeners still owed readings: those listening, and those leaving until their flush lands. */
        fun recipients(): List<StepCountSensor.Listener> = (listeners + flushes.mapNotNull { it.departing }).distinct()

        override fun onSensorChanged(event: SensorEvent) {
            val steps = event.values.firstOrNull()?.toLong() ?: return
            if (event.timestamp - SystemClock.elapsedRealtimeNanos() > FUTURE_TOLERANCE_MILLIS * NANOS_PER_MILLI) return
            val sample =
                StepCountSample(
                    epochMillis = epochAtBootMillis + event.timestamp / NANOS_PER_MILLI,
                    cumulativeSteps = steps
                )
            val targets = synchronized(lock) {
                lastReading = sample
                recipients()
            }
            targets.forEach { it.onReading(sample) }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        override fun onFlushCompleted(sensor: Sensor?) {
            val (completed, targets) = synchronized(lock) {
                val flush = flushes.removeFirstOrNull()
                flush to (listeners + listOfNotNull(flush?.departing)).distinct()
            }
            if (completed == null) return
            targets.forEach { it.onDelivered(completed.requestedAtEpochMillis) }
            completed.done.complete(Unit)
            releaseIfUnused(this)
        }
    }

    override fun start(listener: StepCountSensor.Listener): Boolean {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
        val manager = sensorManager?.takeIf { granted }
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return false
        val joined = synchronized(lock) {
            registration?.also { running ->
                running.listeners += listener
                running.flushes.forEach { if (it.departing === listener) it.departing = null }
            }
        }
        return if (joined != null) {
            synchronized(lock) { joined.lastReading }?.let(listener::onReading)
            true
        } else {
            register(manager, sensor, listener)
        }
    }

    private fun register(manager: SensorManager, sensor: Sensor, listener: StepCountSensor.Listener): Boolean {
        val next = Registration()
        synchronized(lock) {
            next.listeners += listener
            registration = next
        }
        val registered = manager.registerListener(
            next,
            sensor,
            SensorManager.SENSOR_DELAY_NORMAL,
            MAXIMUM_REPORT_LATENCY_MICROS
        )
        if (!registered) synchronized(lock) { if (registration === next) registration = null }
        return registered
    }

    override fun nowEpochMillis(): Long =
        synchronized(lock) { registration }?.nowEpochMillis() ?: clock.nowEpochMillis()

    override suspend fun flush() {
        val running = synchronized(lock) { registration } ?: return
        val flush = requestFlush(running, departing = null)
        withTimeoutOrNull(FLUSH_TIMEOUT_MILLIS) { flush.done.await() }
    }

    override fun stop(listener: StepCountSensor.Listener) {
        val running = synchronized(lock) {
            registration?.takeIf { it.listeners.remove(listener) }
        } ?: return
        // Deliver what the hardware batched before letting go: the completed flush releases the
        // registration if nobody listens any more, and a flush that never completes is cut off so
        // the registration cannot outlive the hike.
        val flush = requestFlush(running, departing = listener)
        if (flush.done.isCompleted) {
            releaseIfUnused(running)
            return
        }
        mainHandler.postDelayed(
            {
                synchronized(lock) { flush.departing = null }
                flush.done.complete(Unit)
                releaseIfUnused(running)
            },
            FLUSH_TIMEOUT_MILLIS
        )
    }

    /** Asks the hardware to deliver [running]'s batch; the flush completes once it has, or at once if it cannot. */
    private fun requestFlush(running: Registration, departing: StepCountSensor.Listener?): Flush {
        val flush = Flush(requestedAtEpochMillis = running.nowEpochMillis(), departing = departing)
        synchronized(lock) { running.flushes.addLast(flush) }
        if (sensorManager?.flush(running) != true) {
            synchronized(lock) { running.flushes.remove(flush) }
            flush.done.complete(Unit)
        }
        return flush
    }

    /** Unregisters [running] once no listener is left and no leaving listener still waits for its batch. */
    private fun releaseIfUnused(running: Registration) {
        val abandoned = synchronized(lock) {
            val idle = running.listeners.isEmpty() && running.flushes.none { it.departing != null }
            if (!idle) return
            if (registration === running) registration = null
            running.flushes.toList().also { running.flushes.clear() }
        }
        sensorManager?.unregisterListener(running)
        abandoned.forEach { it.done.complete(Unit) }
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val FUTURE_TOLERANCE_MILLIS = 1_000L
        const val FLUSH_TIMEOUT_MILLIS = 1_500L
        const val MAXIMUM_REPORT_LATENCY_MICROS = 10_000_000
    }
}
