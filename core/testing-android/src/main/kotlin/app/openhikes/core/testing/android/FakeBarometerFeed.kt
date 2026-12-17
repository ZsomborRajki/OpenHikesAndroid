package app.openhikes.core.testing.android

import app.openhikes.core.location.BarometerFeed
import app.openhikes.core.location.RecordingDistanceEvidenceSource
import app.openhikes.core.model.GapDistanceEvidence
import app.openhikes.core.model.RecordingPoint
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deterministic [BarometerFeed] fake for JVM/Robolectric and instrumented recording tests.
 */
@Singleton
class FakeBarometerFeed @Inject constructor() : BarometerFeed {
    private val altitudeFlow = MutableStateFlow<Double?>(null)

    override var isAvailable: Boolean = false
    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set

    override val relativeAltitudeMeters: StateFlow<Double?> = altitudeFlow.asStateFlow()

    override fun start() {
        startCount += 1
    }

    override fun stop() {
        stopCount += 1
        altitudeFlow.value = null
    }

    fun emitRelativeAltitude(meters: Double) {
        isAvailable = true
        altitudeFlow.value = meters
    }

    fun reset() {
        isAvailable = false
        startCount = 0
        stopCount = 0
        altitudeFlow.value = null
    }
}

/**
 * Deterministic [RecordingDistanceEvidenceSource] fake returning programmed exact distances
 * for sparse recording leg tests, keyed by each leg's start and end time.
 */
@Singleton
class FakeRecordingDistanceEvidenceSource @Inject constructor() : RecordingDistanceEvidenceSource {
    private val responses = LinkedHashMap<Pair<Long, Long>, Double>()
    var defaultDistanceMeters: Double? = null

    /** The latest session and whether it was collecting, as the recorder last reported. */
    var tracked: Pair<String?, Boolean> = null to false
        private set

    override fun track(sessionId: String?, collecting: Boolean) {
        tracked = sessionId to collecting
    }

    override suspend fun gapDistances(
        sessionId: String,
        points: List<RecordingPoint>,
        legs: List<Int>
    ): Map<Int, GapDistanceEvidence> = buildMap {
        for (leg in legs) {
            val from = points[leg - 1].timestampEpochMillis
            val to = points[leg].timestampEpochMillis
            (responses[from to to] ?: defaultDistanceMeters)?.let { put(leg, GapDistanceEvidence.exact(it)) }
        }
    }

    fun setDistance(fromEpochMillis: Long, toEpochMillis: Long, meters: Double) {
        responses[fromEpochMillis to toEpochMillis] = meters
    }

    fun reset() {
        responses.clear()
        defaultDistanceMeters = null
        tracked = null to false
    }
}
