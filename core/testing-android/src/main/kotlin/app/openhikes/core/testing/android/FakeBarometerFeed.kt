package app.openhikes.core.testing.android

import app.openhikes.core.location.BarometerFeed
import app.openhikes.core.location.RecordingDistanceEvidenceSource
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
 * Deterministic [RecordingDistanceEvidenceSource] fake returning programmed pedometer distances
 * for sparse recording leg tests.
 */
@Singleton
class FakeRecordingDistanceEvidenceSource @Inject constructor() : RecordingDistanceEvidenceSource {
    private val responses = LinkedHashMap<Pair<Long, Long>, Double>()
    var defaultDistanceMeters: Double? = null

    override suspend fun distanceMeters(fromEpochMillis: Long, toEpochMillis: Long): Double? =
        responses[fromEpochMillis to toEpochMillis] ?: defaultDistanceMeters

    fun setDistance(fromEpochMillis: Long, toEpochMillis: Long, meters: Double) {
        responses[fromEpochMillis to toEpochMillis] = meters
    }

    fun reset() {
        responses.clear()
        defaultDistanceMeters = null
    }
}
