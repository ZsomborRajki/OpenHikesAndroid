package app.openhikes.core.testing.android

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import app.openhikes.core.data.HealthConnectGateway
import app.openhikes.core.data.HealthConnectOutcome
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * In-memory Health Connect that keeps one session per hike the way the real store keeps one record
 * per client record ID: a write with a lower version than the one held is ignored. The permission
 * request answers at once, without launching anything, with [grantOnRequest].
 */
@Singleton
class FakeHealthConnectGateway @Inject constructor() : HealthConnectGateway {
    /** One session Health Connect holds, as last written. */
    data class StoredSession(val session: HikeHealthSession, val version: Long, val types: Set<HealthConnectDataType>)

    private val sessionsState = MutableStateFlow<Map<HikeId, StoredSession>>(emptyMap())
    private val writeCounter = AtomicInteger(0)
    private val deleteCounter = AtomicInteger(0)
    private val permissionRequestCounter = AtomicInteger(0)
    private val pendingWriteOutcomes = ArrayDeque<HealthConnectOutcome>()
    private val pendingDeleteOutcomes = ArrayDeque<HealthConnectOutcome>()

    /** What Health Connect holds, by hike. */
    val sessions: StateFlow<Map<HikeId, StoredSession>> = sessionsState.asStateFlow()

    @Volatile
    var currentAvailability: HealthConnectAvailability = HealthConnectAvailability.AVAILABLE

    /** The write permissions the hiker has granted. */
    @Volatile
    var grantedTypes: Set<HealthConnectDataType> = emptySet()

    /** What the hiker grants when asked; empty for a hiker who says no. */
    @Volatile
    var grantOnRequest: Set<HealthConnectDataType> = HealthConnectDataType.entries.toSet()

    /** When true, asking for granted permissions fails as an unreachable Health Connect would. */
    @Volatile
    var failsPermissionLookup: Boolean = false

    val writeCount: Int
        get() = writeCounter.get()

    val deleteCount: Int
        get() = deleteCounter.get()

    val permissionRequestCount: Int
        get() = permissionRequestCounter.get()

    /** Answers the next writes with [outcomes] instead of storing them. */
    fun failNextWrites(vararg outcomes: HealthConnectOutcome) {
        synchronized(pendingWriteOutcomes) { pendingWriteOutcomes.addAll(outcomes) }
    }

    /** Answers the next deletions with [outcomes] instead of removing anything. */
    fun failNextDeletes(vararg outcomes: HealthConnectOutcome) {
        synchronized(pendingDeleteOutcomes) { pendingDeleteOutcomes.addAll(outcomes) }
    }

    override fun availability(): HealthConnectAvailability = currentAvailability

    override suspend fun grantedWriteTypes(): Result<Set<HealthConnectDataType>> = if (failsPermissionLookup) {
        Result.failure(IOException("Health Connect unreachable"))
    } else {
        Result.success(grantedTypes)
    }

    override val permissionRequestContract: ActivityResultContract<Unit, Boolean> =
        object : ActivityResultContract<Unit, Boolean>() {
            override fun createIntent(context: Context, input: Unit): Intent = Intent()

            override fun parseResult(resultCode: Int, intent: Intent?): Boolean = canWriteSessions()

            override fun getSynchronousResult(context: Context, input: Unit): SynchronousResult<Boolean> {
                permissionRequestCounter.incrementAndGet()
                grantedTypes = grantedTypes + grantOnRequest
                return SynchronousResult(canWriteSessions())
            }
        }

    override suspend fun writeHikeSession(
        session: HikeHealthSession,
        version: Long,
        types: Set<HealthConnectDataType>
    ): HealthConnectOutcome {
        writeCounter.incrementAndGet()
        val outcome = synchronized(pendingWriteOutcomes) { pendingWriteOutcomes.removeFirstOrNull() }
            ?: if (types.all { it in grantedTypes } && HealthConnectDataType.EXERCISE in types) {
                HealthConnectOutcome.DONE
            } else {
                HealthConnectOutcome.REFUSED
            }
        if (outcome == HealthConnectOutcome.DONE) {
            sessionsState.update { held ->
                val existing = held[session.hikeId]
                if (existing != null && existing.version > version) {
                    held
                } else {
                    held + (session.hikeId to StoredSession(session, version, types))
                }
            }
        }
        return outcome
    }

    override suspend fun deleteHikeSession(hikeId: HikeId, types: Set<HealthConnectDataType>): HealthConnectOutcome {
        deleteCounter.incrementAndGet()
        val outcome = synchronized(pendingDeleteOutcomes) { pendingDeleteOutcomes.removeFirstOrNull() }
            ?: HealthConnectOutcome.DONE
        if (outcome == HealthConnectOutcome.DONE) {
            sessionsState.update { held ->
                val stored = held[hikeId]
                when {
                    stored == null -> held
                    HealthConnectDataType.EXERCISE in types -> held - hikeId
                    else -> held + (hikeId to stored.copy(types = stored.types - types))
                }
            }
        }
        return outcome
    }

    private fun canWriteSessions(): Boolean = HealthConnectDataType.EXERCISE in grantedTypes
}
