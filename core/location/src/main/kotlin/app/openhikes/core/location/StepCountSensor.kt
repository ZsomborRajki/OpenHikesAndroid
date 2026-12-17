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
import app.openhikes.core.model.StepCountSample
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Seam over the hardware step counter, so tests can play readings without a sensor.
 */
interface StepCountSensor {
    /** Receives one listening session's readings, and the hardware's word that its batch is delivered. */
    interface Listener {
        fun onReading(sample: StepCountSample)

        /** Every reading taken up to [throughEpochMillis] has now reached [onReading]. */
        fun onDelivered(throughEpochMillis: Long)
    }

    /** Starts delivering cumulative readings to [listener]; `false` when there is no counter or no access. */
    fun start(listener: Listener): Boolean

    /** Waits, briefly, for readings the hardware has batched but not yet delivered. */
    suspend fun flush()

    /** Stops listening once batched readings are delivered. */
    fun stop()
}

/**
 * [StepCountSensor] over [Sensor.TYPE_STEP_COUNTER].
 *
 * The counter is a low-power hardware sensor: readings are batched for up to
 * [MAXIMUM_REPORT_LATENCY_MICROS] so the phone can sleep, which is safe because a count is
 * cumulative. It needs no foreground activity and keeps counting with the screen off while the
 * location foreground service runs. Readings are stamped on the elapsed-realtime clock and moved
 * onto the wall clock the fixes use through the offset between the two taken when listening
 * starts, so a clock changed by hand mid-run moves no reading (fixes carry GNSS time, and the
 * recorder already refuses fixes that disagree with the wall clock by more than seconds). A
 * reading that would lie in the future is dropped. A completed flush tells the listener up to
 * when its readings are all delivered, since a batched counter's silence proves nothing before.
 *
 * Android 10+ only delivers step counts with [Manifest.permission.ACTIVITY_RECOGNITION]. OpenHikes
 * does not declare or ask for it yet (when to ask is the owner's call), so on a release build the
 * check below always fails and this sensor stays off: recording runs on GPS alone, as before.
 */
@Singleton
internal class AndroidStepCountSensor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val clock: OpenHikesClock
) : StepCountSensor {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val lock = Any()
    private var listener: Listener? = null
    private var pendingFlush: CompletableDeferred<Unit>? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private inner class Listener(val target: StepCountSensor.Listener) : SensorEventListener2 {
        /** Wall-clock time at elapsed-realtime zero, fixed for this listening session. */
        val epochAtBootMillis = clock.nowEpochMillis() - SystemClock.elapsedRealtime()

        /** When each outstanding flush was asked for, oldest first; flushes complete in order. */
        val flushRequestedAt = ArrayDeque<Long>()

        fun nowEpochMillis(): Long = epochAtBootMillis + SystemClock.elapsedRealtime()

        override fun onSensorChanged(event: SensorEvent) {
            val steps = event.values.firstOrNull()?.toLong() ?: return
            if (event.timestamp - SystemClock.elapsedRealtimeNanos() > FUTURE_TOLERANCE_MILLIS * NANOS_PER_MILLI) return
            val takenAt = epochAtBootMillis + event.timestamp / NANOS_PER_MILLI
            target.onReading(StepCountSample(epochMillis = takenAt, cumulativeSteps = steps))
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

        override fun onFlushCompleted(sensor: Sensor?) {
            val (through, unregister) = synchronized(lock) {
                pendingFlush?.complete(Unit)
                pendingFlush = null
                flushRequestedAt.removeFirstOrNull() to (listener !== this)
            }
            through?.let(target::onDelivered)
            if (unregister) sensorManager?.unregisterListener(this)
        }
    }

    override fun start(listener: StepCountSensor.Listener): Boolean {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
        val manager = sensorManager?.takeIf { granted }
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return false
        stop()
        val next = Listener(listener)
        val registered = manager.registerListener(
            next,
            sensor,
            SensorManager.SENSOR_DELAY_NORMAL,
            MAXIMUM_REPORT_LATENCY_MICROS
        )
        if (registered) synchronized(lock) { this.listener = next }
        return registered
    }

    override suspend fun flush() {
        val current = synchronized(lock) { listener }
        val waiting = synchronized(lock) { pendingFlush } ?: current?.let(::requestFlush) ?: return
        withTimeoutOrNull(FLUSH_TIMEOUT_MILLIS) { waiting.await() }
        synchronized(lock) { if (pendingFlush === waiting) pendingFlush = null }
    }

    override fun stop() {
        val stopped = synchronized(lock) { listener.also { listener = null } }
        val manager = sensorManager
        if (stopped == null || manager == null) return
        // Deliver what the hardware batched before unregistering: onFlushCompleted unregisters,
        // and a flush that never completes is cut off so the listener cannot outlive the hike.
        val flushing = requestFlush(stopped)
        if (flushing.isCompleted) {
            manager.unregisterListener(stopped)
        } else {
            mainHandler.postDelayed(
                {
                    manager.unregisterListener(stopped)
                    synchronized(lock) { if (pendingFlush === flushing) pendingFlush = null }
                    flushing.complete(Unit)
                },
                FLUSH_TIMEOUT_MILLIS
            )
        }
    }

    /** Asks the hardware to deliver [target]'s batch; the result completes once it has, or at once if it cannot. */
    private fun requestFlush(target: Listener): CompletableDeferred<Unit> {
        val deferred = CompletableDeferred<Unit>()
        val requestedAt = target.nowEpochMillis()
        synchronized(lock) {
            pendingFlush = deferred
            target.flushRequestedAt.addLast(requestedAt)
        }
        if (sensorManager?.flush(target) != true) {
            synchronized(lock) {
                if (pendingFlush === deferred) pendingFlush = null
                target.flushRequestedAt.remove(requestedAt)
            }
            deferred.complete(Unit)
        }
        return deferred
    }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
        const val FUTURE_TOLERANCE_MILLIS = 1_000L
        const val FLUSH_TIMEOUT_MILLIS = 1_500L
        const val MAXIMUM_REPORT_LATENCY_MICROS = 10_000_000
    }
}
