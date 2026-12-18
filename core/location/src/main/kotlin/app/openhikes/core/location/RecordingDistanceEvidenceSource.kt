package app.openhikes.core.location

import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.model.GapDistanceEvidence
import app.openhikes.core.model.RecordingPoint
import app.openhikes.core.model.StepCountLog
import app.openhikes.core.model.StepCountSample
import app.openhikes.core.model.StepDistanceEvidence
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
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
 * [RecordingDistanceEvidenceSource] that never has evidence: the one the app binds for now.
 *
 * The trail matcher still treats distance evidence as exact, while a step count is only good to
 * about ±10–30 % (stride changes with slope, counters are off by about 5 %), so a count a little
 * high could draw the wrong branch with no review offered. Until the evidence carries its own
 * uncertainty, the step counter the hiker allows for Auto-Pause is not read for distance, and
 * every leg is matched on GPS alone, as before.
 */
@Singleton
internal class NoDistanceEvidenceSource @Inject constructor() : RecordingDistanceEvidenceSource {
    override fun track(sessionId: String?, collecting: Boolean) = Unit

    override suspend fun gapDistances(
        sessionId: String,
        points: List<RecordingPoint>,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> = emptyMap()
}

/**
 * [RecordingDistanceEvidenceSource] reading the hardware step counter through [StepCountSensor],
 * from the same registration Auto-Pause's motion evidence reads.
 *
 * Readings stay in memory for the current recording only and are dropped when it ends, is
 * discarded, or the process dies; a recovered recording starts a fresh run, so legs before the
 * crash simply have no evidence. Whether a count is credible, and the stride that turns it into
 * metres, is decided by [StepDistanceEvidence] from this recording's own fixes.
 */
@Singleton
internal class StepCounterDistanceEvidenceSource @Inject constructor(
    private val sensor: StepCountSensor,
    private val clock: OpenHikesClock,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher
) : RecordingDistanceEvidenceSource {
    private val lock = Any()
    private val log = StepCountLog()
    private var sessionId: String? = null
    private var listening: StepCountSensor.Listener? = null

    override fun track(sessionId: String?, collecting: Boolean) {
        synchronized(lock) {
            val now = clock.nowEpochMillis()
            if (sessionId != this.sessionId) {
                stopListening(now)
                log.clear()
                this.sessionId = sessionId
            }
            when {
                sessionId != null && collecting && listening == null -> {
                    val listenerId = log.begin(now)
                    val next = object : StepCountSensor.Listener {
                        override fun onReading(sample: StepCountSample) {
                            synchronized(lock) { log.add(listenerId, sample) }
                        }

                        override fun onDelivered(throughEpochMillis: Long) {
                            synchronized(lock) { log.confirmDelivered(listenerId, throughEpochMillis) }
                        }
                    }
                    if (sensor.start(next)) listening = next else log.end(now)
                }
                !collecting -> stopListening(now)
            }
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
