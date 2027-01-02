package app.openhikes.core.model

/** The Drive the hiker chose. The permission ID is stable even if an email address changes hands. */
data class DriveAccount(val id: String, val email: String)

/** A random replica ID belongs only to this connection. No account or device ID goes into a hike. */
data class DriveConnection(val account: DriveAccount, val replica: String, val lastSyncedMillis: Long? = null)

enum class DriveSyncStatus {
    OFF,
    CONNECTING,
    SYNCING,
    SYNCED,
    RETRY,
    STORAGE_FULL,
    RECONNECT,
    LIBRARY_UNAVAILABLE,
    UNAVAILABLE,
    NOT_CONFIGURED,
    DISCONNECTING,
    DISCONNECT_FAILED
}

data class DriveSyncState(
    val account: DriveAccount? = null,
    val status: DriveSyncStatus = DriveSyncStatus.OFF,
    val lastSyncedMillis: Long? = null
)
