package app.openhikes.core.data

import androidx.activity.result.contract.ActivityResultContract
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId

/**
 * What a call into Health Connect came to.
 */
enum class HealthConnectOutcome {
    /** Health Connect has it. */
    DONE,

    /** Nothing will take it: the hiker does not let OpenHikes write it, or Health Connect rejects it. */
    REFUSED,

    /** It may yet land: Health Connect was busy, unreachable, or out of quota. */
    FAILED
}

/**
 * The seam between OpenHikes and the hiker's Health Connect store, so every rule about what is
 * written, when, and what is taken back sits above it and is tested against a fake.
 *
 * ## Write-only
 *
 * OpenHikes asks for write permissions and no read permission: nothing in the app needs to read
 * Health Connect. Removing a session is done by the hike's identifier, which every record a write
 * saves carries as its client record ID, so it never has to be read back first.
 */
interface HealthConnectGateway {
    fun availability(): HealthConnectAvailability

    /**
     * The kinds of record the hiker lets OpenHikes write, or a failure when Health Connect could not
     * be asked. Reading granted permissions reads no health data.
     */
    suspend fun grantedWriteTypes(): Result<Set<HealthConnectDataType>>

    /**
     * Asks the hiker for every write permission OpenHikes uses, answering whether hiking sessions
     * may now be written ([HealthConnectDataType.EXERCISE] was granted).
     */
    val permissionRequestContract: ActivityResultContract<Unit, Boolean>

    /**
     * Writes [session] as one hiking session, with whichever of its route, distance, and climb
     * [types] allows, replacing whatever an older [version] of the same hike wrote.
     * Without exercise in [types], replace only metrics of an already written session.
     */
    suspend fun writeHikeSession(
        session: HikeHealthSession,
        version: Long,
        types: Set<HealthConnectDataType>
    ): HealthConnectOutcome

    /** Reports each successful removal even if another record in the same request fails. */
    suspend fun deleteHikeSession(
        hikeId: HikeId,
        types: Set<HealthConnectDataType>,
        onRemoved: suspend (HealthConnectDataType) -> Unit = {}
    ): HealthConnectOutcome
}
