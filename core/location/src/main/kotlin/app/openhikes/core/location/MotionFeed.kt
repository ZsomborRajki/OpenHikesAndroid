package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.SignificantMotionSensor
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.MotionEvidence
import app.openhikes.core.model.MotionEvidencePolicy
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.StepCountSample
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Injectable motion state feed supplying pedestrian / stationary / carried classification when available.
 */
interface MotionFeed {
    val motionState: StateFlow<RecordingMotionState>

    fun start()

    fun stop()
}

/**
 * [MotionFeed] reading the phone's step counter and significant-motion sensor while a recording
 * captures, and turning them into a state through [MotionEvidence].
 *
 * Each [start] begins a fresh run with nothing carried over, so a second recording or one
 * recovered after a crash never inherits the last one's readings; [stop] releases both sensors
 * and says [RecordingMotionState.UNKNOWN]. Without the hiker's permission, or on a phone without a
 * step counter, nothing registers and the state stays unknown, which leaves Auto-Pause on positions
 * alone as before. Access is followed while started: granted mid-recording, the sensors start;
 * withdrawn, they are released and the state returns to unknown.
 *
 * Steps are read through the one shared [StepCountSensor] registration, so the evidence a
 * recording's distance may one day read comes from the same counter at no extra cost.
 */
@Singleton
internal class SensorMotionFeed @Inject constructor(
    private val steps: StepCountSensor,
    private val movement: SignificantMotionSensor,
    private val access: MotionSensorAccess,
    @ApplicationScope private val scope: CoroutineScope
) : MotionFeed {
    private val lock = Any()
    private val state = MutableStateFlow(RecordingMotionState.UNKNOWN)
    override val motionState: StateFlow<RecordingMotionState> = state.asStateFlow()

    /** Bumped by every [start] and [stop], so work begun for an older one lets go of what it took. */
    private var generation = 0L
    private var accessWatch: Job? = null
    private var run: Run? = null

    private inner class Run(val generation: Long) :
        StepCountSensor.Listener,
        SignificantMotionSensor.Listener {
        var evidence: MotionEvidence? = null
        var reconsider: Job? = null
        var reconsiderAtEpochMillis: Long? = null

        override fun onReading(sample: StepCountSample) = update(this) { it.withSteps(sample) }

        override fun onDelivered(throughEpochMillis: Long) = Unit

        override fun onMovement() = update(this) { it.withMovement(steps.nowEpochMillis()) }
    }

    override fun start() {
        val current = synchronized(lock) { ++generation }
        cancelAccessWatch()
        release()
        access.refresh()
        val watch = scope.launch {
            access.isGranted.collect { granted -> if (granted) listen(current) else release(current) }
        }
        val stale = synchronized(lock) {
            (generation != current).also { if (!it) accessWatch = watch }
        }
        if (stale) watch.cancel()
        if (access.isGranted.value) listen(current)
    }

    override fun stop() {
        synchronized(lock) { ++generation }
        cancelAccessWatch()
        release()
    }

    private fun cancelAccessWatch() {
        synchronized(lock) { accessWatch.also { accessWatch = null } }?.cancel()
    }

    private fun listen(forGeneration: Long) {
        val next = synchronized(lock) {
            if (generation != forGeneration || run != null) return
            Run(forGeneration).also { run = it }
        }
        // The evidence exists before the counter starts, since its first reading may arrive at once.
        val detectsMovement = movement.start(next)
        synchronized(lock) {
            next.evidence =
                MotionEvidence.listening(steps.nowEpochMillis(), detectsMovement, MotionEvidencePolicy.Standard)
        }
        val counting = steps.start(next)
        val kept = synchronized(lock) { counting && run === next }
        if (!kept) {
            steps.stop(next)
            movement.stop(next)
            synchronized(lock) { if (run === next) run = null }
            return
        }
        evaluate(next)
    }

    /** Lets go of the sensors, or only of [forGeneration]'s run when given. */
    private fun release(forGeneration: Long? = null) {
        val stopped = synchronized(lock) {
            val current = run ?: return@synchronized null
            if (forGeneration != null && current.generation != forGeneration) return
            run = null
            current.reconsider?.cancel()
            current.reconsider = null
            current
        }
        if (stopped != null) {
            steps.stop(stopped)
            movement.stop(stopped)
        }
        synchronized(lock) { if (run == null) state.value = RecordingMotionState.UNKNOWN }
    }

    private fun update(source: Run, change: (MotionEvidence) -> MotionEvidence) {
        synchronized(lock) {
            if (run !== source) return
            source.evidence = source.evidence?.let(change) ?: return
        }
        evaluate(source)
    }

    /** Publishes what [source] says now, and sets the one timer that asks again when that may change. */
    private fun evaluate(source: Run) {
        synchronized(lock) {
            val evidence = source.evidence?.takeIf { run === source } ?: return
            val now = steps.nowEpochMillis()
            val reading = evidence.readingAt(now)
            state.value = reading.state
            val at = reading.reconsiderAtEpochMillis
            val alreadySet = at == source.reconsiderAtEpochMillis && source.reconsider?.isActive == true
            if (!alreadySet) reconsider(source, at, now)
        }
    }

    /** Replaces [source]'s timer with one that evaluates again at [at]. Caller holds [lock]. */
    private fun reconsider(source: Run, at: Long?, now: Long) {
        source.reconsider?.cancel()
        source.reconsiderAtEpochMillis = at
        source.reconsider = at?.let {
            scope.launch {
                delay((at - now).coerceAtLeast(0L))
                synchronized(lock) {
                    if (source.reconsiderAtEpochMillis != at) return@launch
                    source.reconsiderAtEpochMillis = null
                    source.reconsider = null
                }
                evaluate(source)
            }
        }
    }
}
