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
 * stopped counter's.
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
    private val listeners = LinkedHashSet<StepCountSensor.Listener>()

    val isListening: Boolean
        get() = listeners.isNotEmpty()

    /** Listeners the counter delivers to now; more than one per feature would be a leak. */
    val listenerCount: Int
        get() = listeners.size

    override fun start(listener: StepCountSensor.Listener): Boolean {
        if (!isAvailable) return false
        startCount += 1
        listeners += listener
        return true
    }

    override fun nowEpochMillis(): Long = clock.now().toEpochMilli()

    override suspend fun flush() {
        flushGate?.await()
        listeners.toList().forEach { it.onDelivered(clock.now().toEpochMilli()) }
    }

    override fun stop(listener: StepCountSensor.Listener) {
        if (!listeners.remove(listener)) return
        stopCount += 1
        // Stopping flushes the batch first; a hanging flush never confirms it.
        if (flushGate?.isCompleted != false) listener.onDelivered(clock.now().toEpochMilli())
    }

    fun emit(cumulativeSteps: Long, atEpochMillis: Long = clock.now().toEpochMilli()) {
        val sample = StepCountSample(epochMillis = atEpochMillis, cumulativeSteps = cumulativeSteps)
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
