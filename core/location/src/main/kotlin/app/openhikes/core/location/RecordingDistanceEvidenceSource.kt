package app.openhikes.core.location

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional step/pedometer distance corroboration source queried for sparse recording legs at Stop.
 * Returning `null` falls back to direct geometric displacement without blocking save.
 */
interface RecordingDistanceEvidenceSource {
    suspend fun distanceMeters(fromEpochMillis: Long, toEpochMillis: Long): Double?
}

@Singleton
internal class DefaultRecordingDistanceEvidenceSource @Inject constructor() : RecordingDistanceEvidenceSource {
    override suspend fun distanceMeters(fromEpochMillis: Long, toEpochMillis: Long): Double? = null
}
