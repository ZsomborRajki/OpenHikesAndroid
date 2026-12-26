package app.openhikes.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import app.openhikes.core.database.dao.DriveCheckpointDao
import app.openhikes.core.database.dao.HealthConnectExportDao
import app.openhikes.core.database.dao.HikeLinkDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.TrailDraftDao
import app.openhikes.core.database.dao.TrailStopRecentDao
import app.openhikes.core.database.entity.DriveCheckpointEntity
import app.openhikes.core.database.entity.HealthConnectExportEntity
import app.openhikes.core.database.entity.HikeLinkEntity
import app.openhikes.core.database.entity.HikeLocalStateEntity
import app.openhikes.core.database.entity.PendingDriveCheckpoint
import app.openhikes.core.database.entity.TrailDraftEntity
import app.openhikes.core.database.entity.TrailStopRecentEntity

/**
 * Device-bound state database stored in `noBackupFilesDir` and excluded from both
 * cloud backup and device-to-device transfers.
 *
 * The schema is exported and frozen: raising `version` takes a migration and its test, see
 * [OpenHikesMigrations].
 */
@Database(
    entities = [
        HikeLocalStateEntity::class,
        TrailDraftEntity::class,
        TrailStopRecentEntity::class,
        HealthConnectExportEntity::class,
        HikeLinkEntity::class,
        DriveCheckpointEntity::class,
        PendingDriveCheckpoint::class
    ],
    version = 7,
    exportSchema = true
)
abstract class OpenHikesLocalDatabase : RoomDatabase() {
    abstract fun hikeLocalStateDao(): HikeLocalStateDao

    abstract fun trailDraftDao(): TrailDraftDao

    abstract fun trailStopRecentDao(): TrailStopRecentDao

    abstract fun healthConnectExportDao(): HealthConnectExportDao

    abstract fun hikeLinkDao(): HikeLinkDao

    abstract fun driveCheckpointDao(): DriveCheckpointDao
}
