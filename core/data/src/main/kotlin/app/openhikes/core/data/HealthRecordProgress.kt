package app.openhikes.core.data

import app.openhikes.core.database.dao.HealthConnectExportDao
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId

/** Stable database bits independent of enum order. A route is part of exercise. */
private val recordBits = mapOf(
    HealthConnectDataType.EXERCISE to 1,
    HealthConnectDataType.DISTANCE to 2,
    HealthConnectDataType.ELEVATION_GAINED to 4
)

private fun Set<HealthConnectDataType>.recordMask(): Int = sumOf { recordBits.getValue(it) }

private fun Int.recordTypes(): Set<HealthConnectDataType> = recordBits.filterValues { this and it != 0 }.keys

/**
 * Begin each revision with all records the last one may have left, including unacknowledged
 * writes. Track possible records for deletion separately from confirmed records for replacement.
 * The pending set belongs to this revision alone. Only an exercise write may add new metrics.
 */
internal class HealthRecordProgress(
    private val filing: HealthConnectExportEntity,
    private val dao: HealthConnectExportDao,
    private val gateway: HealthConnectGateway
) {
    var possible = filing.possibleRecords.recordTypes()
        private set

    private var confirmed = filing.confirmedRecords.recordTypes()
    private var pending = filing.pendingRecords?.recordTypes() ?: possible

    /**
     * With exercise withheld, only replace metrics already known to belong to an exported session.
     * A write with no answer might require cleanup, but does not prove the session exists.
     */
    private fun inserts(
        available: Set<HealthConnectDataType>,
        grants: Set<HealthConnectDataType>
    ): Set<HealthConnectDataType> {
        val exercise = HealthConnectDataType.EXERCISE
        val writable = available.intersect(grants)
        val candidates = if (exercise in grants && (filing.pendingRecords == null || exercise !in possible)) {
            writable
        } else {
            writable.intersect(pending)
        }
        return when {
            exercise in candidates -> candidates
            exercise !in confirmed -> emptySet()
            exercise in grants && !confirmed.containsAll(candidates) -> candidates + exercise
            else -> candidates.intersect(confirmed)
        }
    }

    suspend fun write(session: HikeHealthSession, grants: Set<HealthConnectDataType>): HealthConnectOutcome {
        val available = HealthConnectRecords.availableRecords(session)
        val inserts = inserts(available, grants)
        if (inserts.isNotEmpty()) {
            val outcome = insert(session, inserts, grants)
            if (outcome != HealthConnectOutcome.DONE) return outcome
        }
        remove((pending - available).intersect(grants))
        return if (pending.isEmpty() && HealthConnectDataType.EXERCISE in confirmed) {
            HealthConnectOutcome.DONE
        } else {
            HealthConnectOutcome.FAILED
        }
    }

    private suspend fun insert(
        session: HikeHealthSession,
        types: Set<HealthConnectDataType>,
        grants: Set<HealthConnectDataType>
    ): HealthConnectOutcome {
        possible += types
        pending += types
        if (!track()) return HealthConnectOutcome.FAILED
        val withRoute = HealthConnectDataType.EXERCISE in types && HealthConnectDataType.EXERCISE_ROUTE in grants
        val request = if (withRoute) types + HealthConnectDataType.EXERCISE_ROUTE else types
        val outcome = gateway.writeHikeSession(session, filing.version, request)
        if (outcome == HealthConnectOutcome.DONE) {
            confirmed += types
            pending -= types
            track()
        }
        return outcome
    }

    suspend fun remove(types: Set<HealthConnectDataType>) {
        if (types.isEmpty()) return
        // A removal can land without answering. A newer edit must not treat a record
        // about to be removed as proof that a standalone metric can be sent.
        confirmed -= types
        if (!track()) return
        gateway.deleteHikeSession(HikeId(filing.hikeId), types) { type ->
            possible -= type
            pending -= type
            track()
        }
    }

    private suspend fun track(): Boolean = dao.track(
        filing.hikeId,
        filing.version,
        possible.recordMask(),
        confirmed.recordMask(),
        pending.recordMask()
    ) == 1
}
