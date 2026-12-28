package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The hike id combines the walk id and a prefix of its digest. The receipt commits with
 * the hike and has no foreign key so it survives deletion, even if the inbox note failed.
 * Only the phone reads these receipts. Drive sync never includes them.
 */
@Entity(tableName = "watch_walk_receipts")
data class WatchWalkReceiptEntity(@PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String)
