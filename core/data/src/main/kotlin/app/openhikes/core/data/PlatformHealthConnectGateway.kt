package app.openhikes.core.data

import android.content.Context
import android.content.Intent
import android.os.RemoteException
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.model.HealthConnectAvailability
import app.openhikes.core.model.HealthConnectDataType
import app.openhikes.core.model.HikeHealthSession
import app.openhikes.core.model.HikeId
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * [HealthConnectGateway] over the Jetpack Health Connect client. From Android 14 Health Connect is
 * part of the platform, so on OpenHikes's floor it is there unless the device or profile has none.
 *
 * Health Connect reports a refusal as a [SecurityException] and a record it will not take as an
 * [IllegalArgumentException]. A refused insert ends the write. A refused removal stays owed, even
 * after a successful insert, because a permission can disappear between the check and the call.
 */
@Singleton
internal class PlatformHealthConnectGateway internal constructor(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher,
    @Volatile private var connectedClient: HealthConnectClient?
) : HealthConnectGateway {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ) : this(context, ioDispatcher, connectedClient = null)

    private val client: HealthConnectClient?
        get() = connectedClient ?: if (availability() == HealthConnectAvailability.AVAILABLE) {
            HealthConnectClient.getOrCreate(context).also { connectedClient = it }
        } else {
            null
        }

    override fun availability(): HealthConnectAvailability = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> HealthConnectAvailability.AVAILABLE
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> HealthConnectAvailability.NEEDS_UPDATE
        else -> HealthConnectAvailability.UNAVAILABLE
    }

    override suspend fun grantedWriteTypes(): Result<Set<HealthConnectDataType>> = withContext(ioDispatcher) {
        val healthConnect = client ?: return@withContext Result.success(emptySet())
        try {
            Result.success(
                HealthConnectRecords.grantedTypes(healthConnect.permissionController.getGrantedPermissions())
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RemoteException) {
            Result.failure(error)
        } catch (error: IOException) {
            Result.failure(error)
        } catch (error: IllegalStateException) {
            Result.failure(error)
        }
    }

    override val permissionRequestContract: ActivityResultContract<Unit, Boolean> = HikeSessionPermissionContract()

    override suspend fun writeHikeSession(
        session: HikeHealthSession,
        version: Long,
        types: Set<HealthConnectDataType>
    ): HealthConnectOutcome = withContext(ioDispatcher) {
        val healthConnect = client ?: return@withContext HealthConnectOutcome.FAILED
        val records = try {
            val zone = ZoneId.systemDefault()
            if (HealthConnectDataType.EXERCISE in types) {
                HealthConnectRecords.recordsFor(session, version, types, zone)
            } else {
                HealthConnectRecords.metricsFor(session, version, types, zone)
            }
        } catch (_: IllegalArgumentException) {
            return@withContext HealthConnectOutcome.REFUSED
        }
        if (records.isEmpty()) return@withContext HealthConnectOutcome.REFUSED
        val written = call { healthConnect.insertRecords(records) }
        if (written != HealthConnectOutcome.DONE) return@withContext written

        // REFUSED would settle the write. Once inserted, any unfinished cleanup needs a retry.
        val stale = types - HealthConnectRecords.availableRecords(session)
        if (healthConnect.removeRecords(session.hikeId, stale) == HealthConnectOutcome.DONE) {
            HealthConnectOutcome.DONE
        } else {
            HealthConnectOutcome.FAILED
        }
    }

    override suspend fun deleteHikeSession(
        hikeId: HikeId,
        types: Set<HealthConnectDataType>,
        onRemoved: suspend (HealthConnectDataType) -> Unit
    ): HealthConnectOutcome = withContext(ioDispatcher) {
        val healthConnect = client ?: return@withContext HealthConnectOutcome.FAILED
        val targets = types - HealthConnectDataType.EXERCISE_ROUTE
        if (targets.isEmpty()) return@withContext HealthConnectOutcome.REFUSED
        healthConnect.removeRecords(hikeId, targets, onRemoved)
    }

    private suspend fun HealthConnectClient.removeRecords(
        hikeId: HikeId,
        types: Set<HealthConnectDataType>,
        onRemoved: suspend (HealthConnectDataType) -> Unit = {}
    ): HealthConnectOutcome {
        var outcome = HealthConnectOutcome.DONE
        for (type in types) {
            val (recordType, clientId) = HealthConnectRecords.deletionTarget(hikeId, type) ?: continue
            val removed = call { deleteRecords(recordType, emptyList(), listOf(clientId)) }
            if (removed == HealthConnectOutcome.DONE) {
                onRemoved(type)
            } else if (outcome != HealthConnectOutcome.FAILED) {
                outcome = removed
            }
        }
        return outcome
    }

    private suspend fun call(block: suspend () -> Unit): HealthConnectOutcome = try {
        block()
        HealthConnectOutcome.DONE
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SecurityException) {
        HealthConnectOutcome.REFUSED
    } catch (_: IllegalArgumentException) {
        HealthConnectOutcome.REFUSED
    } catch (_: RemoteException) {
        HealthConnectOutcome.FAILED
    } catch (_: IOException) {
        HealthConnectOutcome.FAILED
    } catch (_: IllegalStateException) {
        HealthConnectOutcome.FAILED
    }

    /**
     * Health Connect's own permission screen, asked for every write permission OpenHikes uses at
     * once, answering whether hiking sessions may be written.
     */
    private class HikeSessionPermissionContract : ActivityResultContract<Unit, Boolean>() {
        private val delegate = PermissionController.createRequestPermissionResultContract()

        override fun createIntent(context: Context, input: Unit): Intent =
            delegate.createIntent(context, HealthConnectRecords.requestedPermissions)

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            canWriteSessions(delegate.parseResult(resultCode, intent))

        override fun getSynchronousResult(context: Context, input: Unit): SynchronousResult<Boolean>? =
            delegate.getSynchronousResult(context, HealthConnectRecords.requestedPermissions)
                ?.let { SynchronousResult(canWriteSessions(it.value)) }

        private fun canWriteSessions(granted: Set<String>): Boolean =
            HealthConnectDataType.EXERCISE in HealthConnectRecords.grantedTypes(granted)
    }
}
