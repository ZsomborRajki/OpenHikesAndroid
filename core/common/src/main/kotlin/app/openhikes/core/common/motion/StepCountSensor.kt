package app.openhikes.core.common.motion

import app.openhikes.core.model.StepCountSample

/**
 * Seam over the phone's hardware step counter, so tests can play readings without a sensor.
 *
 * One registration of the counter serves every listener: Auto-Pause's motion evidence and a
 * recording's distance evidence read the same readings, stamped on the same clock, and the
 * counter runs while any of them listens. A listener that joins a counter already running hears
 * readings from then on; the count it starts from is its first reading.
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

    /**
     * Now, on the clock readings are stamped with: the wall clock as it stood when the counter
     * started, run on by elapsed time, so a clock changed by hand moves neither.
     */
    fun nowEpochMillis(): Long

    /**
     * Asks the hardware to deliver what it has batched and waits, briefly, for it. Once it has,
     * every listener hears [Listener.onDelivered]; a counter that cannot flush says nothing.
     */
    suspend fun flush()

    /**
     * Stops delivering to [listener] once readings batched before now reach it; the counter stops
     * with its last listener.
     */
    fun stop(listener: Listener)
}
