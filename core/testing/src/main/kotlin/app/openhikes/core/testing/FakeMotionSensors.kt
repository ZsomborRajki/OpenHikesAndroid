package app.openhikes.core.testing

import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.SignificantMotionSensor
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.StepCountSample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [StepCountSensor] fake playing cumulative counts stamped on the test clock to every listener,
 * as the one hardware registration does; readings sent while nobody listens are lost, like a
 * stopped counter's. A listener that joins while another listens first hears the last reading
 * delivered, however old, as the real registration hands it over.
 *
 * [holdsBatch] plays the screen-off counter, a non-wake-up sensor whose readings wait in the
 * sensor hub: they reach listeners only with [deliverBatch] (the phone waking) or a completed
 * [flush]. [completesFlushes] off plays a counter that never confirms a flush.
 */
class FakeStepCountSensor(private val clock: TestClock) : StepCountSensor {
    /** Whether the phone has a counter the hiker allows OpenHikes to read. */
    var isAvailable: Boolean = true
    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set

    /** While set and open, flushes never complete: nothing confirms the batch was delivered. */
    var flushGate: CompletableDeferred<Unit>? = null

    /** While true, readings wait in the batch instead of reaching listeners. */
    var holdsBatch: Boolean = false

    /** While false, a flush returns without delivering anything or confirming the batch. */
    var completesFlushes: Boolean = true

    /** Flushes asked for, completed or not. */
    var flushCount: Int = 0
        private set

    private val listeners = LinkedHashSet<StepCountSensor.Listener>()
    private val batch = ArrayList<StepCountSample>()

    /** The last reading delivered while the registration runs; forgotten when it stops. */
    private var lastReading: StepCountSample? = null

    val isListening: Boolean
        get() = listeners.isNotEmpty()

    /** Listeners the counter delivers to now; more than one per feature would be a leak. */
    val listenerCount: Int
        get() = listeners.size

    override fun start(listener: StepCountSensor.Listener): Boolean {
        if (!isAvailable) return false
        startCount += 1
        val joining = listeners.isNotEmpty() && listener !in listeners
        listeners += listener
        if (joining) lastReading?.let(listener::onReading)
        return true
    }

    override fun nowEpochMillis(): Long = clock.now().toEpochMilli()

    override suspend fun flush() {
        flushCount += 1
        if (!completesFlushes) return
        val requestedAt = clock.now().toEpochMilli()
        flushGate?.await()
        deliverBatch()
        listeners.toList().forEach { it.onDelivered(requestedAt) }
    }

    /** The phone wakes and the batched readings arrive, with no word that the batch is complete. */
    fun deliverBatch() {
        val held = batch.toList()
        batch.clear()
        held.forEach(::deliver)
    }

    override fun stop(listener: StepCountSensor.Listener) {
        if (!listeners.remove(listener)) return
        stopCount += 1
        if (listeners.isEmpty()) lastReading = null
        // Stopping flushes the batch first; a hanging flush never confirms it.
        if (flushGate?.isCompleted != false) listener.onDelivered(clock.now().toEpochMilli())
    }

    fun emit(cumulativeSteps: Long, atEpochMillis: Long = clock.now().toEpochMilli()) {
        val sample = StepCountSample(epochMillis = atEpochMillis, cumulativeSteps = cumulativeSteps)
        if (holdsBatch) {
            if (listeners.isNotEmpty()) batch += sample
        } else {
            deliver(sample)
        }
    }

    private fun deliver(sample: StepCountSample) {
        if (listeners.isEmpty()) return
        lastReading = sample
        listeners.toList().forEach { it.onReading(sample) }
    }
}

/**
 * [SignificantMotionSensor] fake: [move] fires it, and only while something listens.
 */
class FakeSignificantMotionSensor : SignificantMotionSensor {
    /** Whether the phone has a significant-motion sensor. */
    var isAvailable: Boolean = true
    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set
    private var listener: SignificantMotionSensor.Listener? = null

    val isListening: Boolean
        get() = listener != null

    override fun start(listener: SignificantMotionSensor.Listener): Boolean {
        if (!isAvailable) return false
        startCount += 1
        this.listener = listener
        return true
    }

    override fun stop(listener: SignificantMotionSensor.Listener) {
        if (this.listener !== listener) return
        stopCount += 1
        this.listener = null
    }

    fun move() {
        listener?.onMovement()
    }
}

/**
 * [MotionSensorAccess] fake: the hiker's answer is [isGranted]'s value until a test changes it
 * with [grant] or [revoke]; [refresh] counts the checks the app makes.
 */
class FakeMotionSensorAccess(granted: Boolean = true, override val isSupported: Boolean = true) : MotionSensorAccess {
    private val granted = MutableStateFlow(granted)
    override val isGranted: StateFlow<Boolean> = this.granted.asStateFlow()

    var refreshCount: Int = 0
        private set

    override fun refresh() {
        refreshCount += 1
    }

    fun grant() {
        granted.value = true
    }

    fun revoke() {
        granted.value = false
    }
}
