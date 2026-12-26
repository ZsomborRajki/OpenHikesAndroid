package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * A change token for a hike that has taken part in sync. Only deleting the actual row can
 * mark it deleted. Losing a database, recovering an older library, or never having this hike
 * says nothing about whether the hiker deleted it.
 */
@Entity(tableName = "hike_revisions")
data class HikeRevisionEntity(
    @PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String,
    val revision: String,
    val deleted: Boolean,
    /** Opaque receipts, newest first. Local edits move [revision] without losing sync history. */
    @ColumnInfo(name = "applied_revision") val appliedRevision: String? = null
)
