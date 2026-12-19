package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.SignificantMotionSensor
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.MotionEvidence
import app.openhikes.core.model.MotionEvidencePolicy
import app.openhikes.core.model.MotionReading
import app.openhikes.core.model.RecordingMotionState
import app.openhikes.core.model.StepCountSample
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Injectable motion state feed supplying pedestrian / stationary / carried classification when available.
 */
interface MotionFeed {
    val motionState: StateFlow<RecordingMotionState>

    fun start()

    fun stop()

    /**
     * What the evidence says right now. It can be less than [motionState] last published: a
     * stillness whose confirmation has run out while the phone slept is unknown here at once.
     */
    fun currentState(): RecordingMotionState = motionState.value

    /** Brings the evidence up to date (the sensors deliver what they batched) before a decision rests on it. */
    suspend fun refresh() = Unit
}

/**
 * [MotionFeed] reading the phone's step counter and significant-motion sensor while a recording
 * captures with Auto-Pause on, and turning them into a state through [MotionEvidence].
 *
 * The sensors serve Auto-Pause alone, so they are read only while it is on: turned off
 * mid-recording, they are released and the state returns to unknown; turned back on, a fresh run
 * starts. Each [start] begins a fresh run with nothing carried over, so a second recording or one
 * recovered after a crash never inherits the last one's readings; [stop] releases both sensors
 * and says [RecordingMotionState.UNKNOWN]. Without the hiker's permission, or on a phone without a
 * step counter, nothing registers and the state stays unknown, which leaves Auto-Pause on positions
 * alone as before. Access is followed while started: granted mid-recording, the sensors start;
 * withdrawn, they are released and the state returns to unknown.
 *
 * The counter is a non-wake-up sensor: with the screen off its readings wait in the sensor hub
 * until something wakes the phone. So stillness is never read from its silence alone: whenever
 * the evidence waits on the counter ([MotionReading.flushFromEpochMillis]), the counter is asked
 * to deliver its batch, and only its word that the batch is delivered lets the evidence say still.
 *
 * Steps are read through the one shared [StepCountSensor] registration, so the distance evidence
 * a recording reads across its GPS gaps ([StepCounterDistanceEvidenceSource]) comes from the same
 * counter at no extra cost.
 */
@Singleton
internal class SensorMotionFeed @Inject constructor(
    private val steps: StepCountSensor,
    private val movement: SignificantMotionSensor,
    private val access: MotionSensorAccess,
    private val userSettingsRepository: UserSettingsRepository,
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

        /** The one timer that asks again, flushing the counter first when the evidence waits on it. */
        var wake: Job? = null
        var wakeAtEpochMillis: Long? = null

        /** When this run last asked the counter for its batch: one that never answers is not asked in a loop. */
        var lastFlushAtEpochMillis: Long? = null

        override fun onReading(sample: StepCountSample) = update(this) { it.withSteps(sample) }

        override fun onDelivered(throughEpochMillis: Long) = update(this) { it.withDelivered(throughEpochMillis) }

        override fun onMovement() = update(this) { it.withMovement(steps.nowEpochMillis()) }
    }

    override fun start() {
        val current = synchronized(lock) { ++generation }
        cancelAccessWatch()
        release()
        access.refresh()
        val autoPauseEnabled = userSettingsRepository.userSettings.map { it.autoPauseEnabled }
        val watch = scope.launch {
            combine(access.isGranted, autoPauseEnabled) { granted, enabled -> granted && enabled }
                .distinctUntilChanged()
                .collect { wanted -> if (wanted) listen(current) else release(current) }
        }
        val stale = synchronized(lock) {
            (generation != current).also { if (!it) accessWatch = watch }
        }
        if (stale) watch.cancel()
    }

    override fun stop() {
        synchronized(lock) { ++generation }
        cancelAccessWatch()
        release()
    }

    override fun currentState(): RecordingMotionState = synchronized(lock) {
        val source = run ?: return@synchronized RecordingMotionState.UNKNOWN
        source.evidence?.readingAt(steps.nowEpochMillis())?.state ?: RecordingMotionState.UNKNOWN
    }

    override suspend fun refresh() {
        val source = synchronized(lock) { run?.also { it.lastFlushAtEpochMillis = steps.nowEpochMillis() } } ?: return
        steps.flush()
        evaluate(source)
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
            val current = run
            if (current == null || (forGeneration != null && current.generation != forGeneration)) {
                null
            } else {
                run = null
                current.wake?.cancel()
                current.wake = null
                current
            }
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
            val at = wakeAt(source, reading)
            val alreadySet = at == source.wakeAtEpochMillis && source.wake?.isActive == true
            if (!alreadySet) schedule(source, at, now)
        }
    }

    /**
     * When [source] should look again: when [reading] may change by itself, or, sooner, when the
     * evidence waits on the counter's batch, no more often than once per refresh interval.
     */
    private fun wakeAt(source: Run, reading: MotionReading): Long? {
        val flushAt = reading.flushFromEpochMillis?.let { from ->
            val retryFrom = source.lastFlushAtEpochMillis?.let { it + MotionEvidencePolicy.Standard.stillRefreshMillis }
            maxOf(from, retryFrom ?: from)
        }
        return listOfNotNull(reading.reconsiderAtEpochMillis, flushAt).minOrNull()
    }

    /** Replaces [source]'s timer with one that looks again at [at]. Caller holds [lock]. */
    private fun schedule(source: Run, at: Long?, now: Long) {
        source.wake?.cancel()
        source.wakeAtEpochMillis = at
        // Started only once it is recorded as the timer, since an undelayed one may run at once.
        source.wake = at?.let {
            scope.launch(start = CoroutineStart.LAZY) {
                delay((at - now).coerceAtLeast(0L))
                val flushing = synchronized(lock) {
                    if (source.wakeAtEpochMillis != at || run !== source) return@launch
                    source.wakeAtEpochMillis = null
                    source.wake = null
                    val nowMillis = steps.nowEpochMillis()
                    val flushFrom = source.evidence?.readingAt(nowMillis)?.flushFromEpochMillis
                    (flushFrom != null && flushFrom <= nowMillis).also { flushing ->
                        if (flushing) source.lastFlushAtEpochMillis = nowMillis
                    }
                }
                // Readings and the counter's word arrive through the listener while this waits.
                if (flushing) steps.flush()
                evaluate(source)
            }
        }
        source.wake?.start()
    }
}
