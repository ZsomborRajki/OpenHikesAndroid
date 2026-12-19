package app.openhikes.core.location

import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.model.GapDistanceEvidence
import app.openhikes.core.model.MotionSensorsDisclosure
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.StepCountLog
import app.openhikes.core.model.StepCountSample
import app.openhikes.core.model.StepDistanceEvidence
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Optional on-device distance evidence for the sparse legs of a recording, asked for at Stop only.
 *
 * Live matching never uses it. An empty answer leaves the matcher on GPS alone, with the
 * ambiguity and raw trace kept for review, so recording works the same without any evidence.
 */
interface RecordingDistanceEvidenceSource {
    /**
     * Follows the recording: collect for [sessionId] while [collecting], stop while paused, and
     * forget everything when the session changes or ends (`null`).
     */
    fun track(sessionId: String?, collecting: Boolean)

    /**
     * Distances, each with the error the source knows it has, for [legs] (each the index of a
     * leg's end point in [points]) of [sessionId].
     */
    suspend fun gapDistances(
        sessionId: String,
        points: List<RecordingPoint>,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence>
}

/**
 * [RecordingDistanceEvidenceSource] reading the hardware step counter through [StepCountSensor],
 * from the same registration Auto-Pause's motion evidence reads.
 *
 * ## When it reads
 *
 * Only while a recording captures fixes with its sensors started, which waits for its foreground
 * service ([track], [StartedMotionFeed]), and the hiker has allowed it all three ways:
 * Android's physical activity permission ([MotionSensorAccess]), Auto-Pause on, and Continue on
 * the Motion Sensors explanation that names this use ([MotionSensorsDisclosure.allowsGapPaths]).
 * That is exactly when Auto-Pause's motion evidence reads the counter, except that a hiker who
 * allowed the sensors under the explanation that named Auto-Pause alone has their counts used for
 * that alone. Each condition is followed while a recording runs: one that goes false ends the
 * counter's run, so no count spans the time it was off; access withdrawn also forgets every count
 * read so far.
 *
 * ## What it keeps
 *
 * Readings stay in memory for the current recording only and are dropped when it ends, is
 * discarded, or the process dies; a recovered recording starts a fresh run, so legs before the
 * crash simply have no evidence. A reading the shared registration hands a joining listener may
 * be old: it counts as the count at the moment listening began, never earlier, so no count
 * reaches back to before the hiker allowed it. Whether a count is credible, and the stride that
 * turns it into metres, is decided by [StepDistanceEvidence] from this recording's own fixes.
 *
 * ## At Stop
 *
 * [gapDistances] asks the counter to deliver what it batched, which the sensor gives up on after
 * its own short wait, and the recording engine gives the whole answer
 * [RecordingLiveTrailMatcher.DISTANCE_EVIDENCE_BUDGET_MILLIS] before saving without it. The
 * recording has stopped capturing by then, so this source is no longer listening whatever the
 * answer: a flush cut short leaves nothing registered.
 */
@Singleton
internal class StepCounterDistanceEvidenceSource @Inject constructor(
    private val sensor: StepCountSensor,
    private val access: MotionSensorAccess,
    userSettingsRepository: UserSettingsRepository,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    @ApplicationScope scope: CoroutineScope
) : RecordingDistanceEvidenceSource {
    private val lock = Any()
    private val log = StepCountLog()
    private var sessionId: String? = null
    private var collecting = false
    private var granted = false
    private var agreed = false
    private var listening: StepCountSensor.Listener? = null

    init {
        val agreedInSettings = userSettingsRepository.userSettings
            .map { it.autoPauseEnabled && MotionSensorsDisclosure.allowsGapPaths(it.motionDisclosureAcceptedVersion) }
        scope.launch {
            combine(access.isGranted, agreedInSettings) { granted, agreed -> granted to agreed }
                .distinctUntilChanged()
                .collect { (granted, agreed) -> allow(granted, agreed) }
        }
    }

    override fun track(sessionId: String?, collecting: Boolean) {
        val began = synchronized(lock) {
            val now = clock.nowEpochMillis()
            val changed = sessionId != this.sessionId
            if (changed) {
                stopListening(now)
                log.clear()
                this.sessionId = sessionId
            }
            this.collecting = collecting
            follow(now)
            changed && sessionId != null
        }
        // Access is checked afresh for each recording; the answer arrives through [allow].
        if (began) access.refresh()
    }

    private fun allow(granted: Boolean, agreed: Boolean) {
        synchronized(lock) {
            val now = clock.nowEpochMillis()
            val withdrawn = this.granted && !granted
            this.granted = granted
            this.agreed = agreed
            follow(now)
            if (withdrawn) log.clear()
        }
    }

    /** Starts or stops listening to match what the recording and the hiker allow. Caller holds [lock]. */
    private fun follow(now: Long) {
        val wanted = sessionId != null && collecting && granted && agreed
        when {
            wanted && listening == null -> startListening(now)
            !wanted -> stopListening(now)
        }
    }

    private fun startListening(now: Long) {
        val listenerId = log.begin(now)
        val next = object : StepCountSensor.Listener {
            override fun onReading(sample: StepCountSample) {
                synchronized(lock) { log.add(listenerId, sample) }
            }

            override fun onDelivered(throughEpochMillis: Long) {
                synchronized(lock) { log.confirmDelivered(listenerId, throughEpochMillis) }
            }
        }
        listening = next
        if (!sensor.start(next)) {
            listening = null
            log.end(now)
        }
    }

    override suspend fun gapDistances(
        sessionId: String,
        points: List<RecordingPoint>,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> {
        if (legs.isNotEmpty() && synchronized(lock) { this.sessionId == sessionId }) sensor.flush()
        val trace = synchronized(lock) {
            log.snapshot(clock.nowEpochMillis()).takeIf { this.sessionId == sessionId && legs.isNotEmpty() }
        }
        return if (trace == null) {
            emptyMap()
        } else {
            withContext(defaultDispatcher) { StepDistanceEvidence.gapDistances(points, trace, legs) }
        }
    }

    private fun stopListening(nowEpochMillis: Long) {
        val stopped = listening ?: return
        listening = null
        log.end(nowEpochMillis)
        sensor.stop(stopped)
    }
}
