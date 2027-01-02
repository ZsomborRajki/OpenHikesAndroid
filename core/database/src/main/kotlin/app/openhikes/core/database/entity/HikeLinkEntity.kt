package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One link this device shared a hike by, kept in the device-local database because its key is
 * what stops the link, and a backup handed to somebody else must not carry it.
 *
 * A row is written before its hike is sent and goes only once the link is stopped, or when nothing
 * was sent after all, so no link is ever out there that this device has no key for. It outlives its
 * hike: deleting a hike stops its links, which may have to wait for a connection.
 */
@Entity(tableName = "hike_links", indices = [Index("hike_id")])
data class HikeLinkEntity(
    @PrimaryKey @ColumnInfo(name = "link_key") val linkKey: String,
    @ColumnInfo(name = "hike_id") val hikeId: String,
    /** Which document the link holds, so an unchanged hike is given the link it already has. */
    @ColumnInfo(name = "digest") val digest: String,
    @ColumnInfo(name = "created_at") val createdAtEpochMillis: Long,
    /** The site said it has the hike. Until then the save may or may not have landed. */
    @ColumnInfo(name = "is_confirmed") val isConfirmed: Boolean = false,
    /** The link is to be stopped, and is never handed out again. */
    @ColumnInfo(name = "is_stopping") val isStopping: Boolean = false
)
