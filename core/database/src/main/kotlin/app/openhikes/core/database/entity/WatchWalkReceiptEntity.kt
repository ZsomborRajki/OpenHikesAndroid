package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * New hike ids use the full walk id and digest. Migrated ids carry only a digest prefix
 * and rely on the inbox to distinguish versions with the same prefix. The receipt commits with
 * the hike and has no foreign key so it survives deletion, even if the inbox note failed.
 * Only the phone reads these receipts. Drive sync never includes them.
 */
@Entity(tableName = "watch_walk_receipts")
data class WatchWalkReceiptEntity(@PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String)
