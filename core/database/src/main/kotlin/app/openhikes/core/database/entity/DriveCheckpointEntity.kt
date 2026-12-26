package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity

/** The last common version of one hike on this device and in this particular Drive. */
@Entity(tableName = "drive_checkpoints", primaryKeys = ["account_id", "hike_id"])
data class DriveCheckpointEntity(
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    val revision: String,
    @ColumnInfo(name = "file_id") val fileId: String,
    @ColumnInfo(name = "version_json") val versionJson: String
)

/** Prepared locally before the portable transaction records its opaque revision token. */
@Entity(tableName = "pending_drive_checkpoints", primaryKeys = ["account_id", "hike_id"])
data class PendingDriveCheckpoint(@Embedded val checkpoint: DriveCheckpointEntity)
