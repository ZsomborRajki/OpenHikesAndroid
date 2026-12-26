package app.openhikes.core.common.sync

import app.openhikes.core.model.DriveConnection

/** A missing or unreadable preference never grants permission to sync. */
interface DriveConnectionStore {
    suspend fun read(): DriveConnection?
    suspend fun write(connection: DriveConnection?)
}
