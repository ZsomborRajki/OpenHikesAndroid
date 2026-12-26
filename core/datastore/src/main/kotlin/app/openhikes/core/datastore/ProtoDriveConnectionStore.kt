package app.openhikes.core.datastore

import androidx.datastore.core.DataStore
import app.openhikes.core.common.sync.DriveConnectionStore
import app.openhikes.core.model.DriveAccount
import app.openhikes.core.model.DriveConnection
import javax.inject.Inject
import kotlinx.coroutines.flow.first

internal val UserPreferences.hasDriveConnection: Boolean
    get() = driveAccountId.isNotBlank() && driveEmail.isNotBlank() && driveReplica.isNotBlank()

/** In the phone's excluded preferences, outside every manual backup and the library itself. */
class ProtoDriveConnectionStore @Inject constructor(private val preferences: DataStore<UserPreferences>) :
    DriveConnectionStore {
    override suspend fun read(): DriveConnection? {
        val stored = preferences.data.first()
        if (!stored.hasDriveConnection) return null
        return DriveConnection(
            DriveAccount(stored.driveAccountId, stored.driveEmail),
            stored.driveReplica,
            if (stored.hasDriveLastSyncedMillis()) stored.driveLastSyncedMillis else null
        )
    }

    override suspend fun write(connection: DriveConnection?) {
        preferences.updateData { prefs ->
            prefs.copy {
                driveAccountId = connection?.account?.id.orEmpty()
                driveEmail = connection?.account?.email.orEmpty()
                driveReplica = connection?.replica.orEmpty()
                val last = connection?.lastSyncedMillis
                if (last == null) clearDriveLastSyncedMillis() else driveLastSyncedMillis = last
            }
        }
    }
}
