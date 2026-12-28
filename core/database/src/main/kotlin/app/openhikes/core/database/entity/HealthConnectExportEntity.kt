package app.openhikes.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * What this device owes Health Connect for one recorded hike, kept in the device-local database
 * because only the device that wrote a session can find it again.
 *
 * A row outlives its hike: a deletion leaves it owed so the session can be taken out of Health
 * Connect, by the hike's identifier, after the hike itself is gone.
 */
@Entity(tableName = "health_connect_export")
data class HealthConnectExportEntity(
    @PrimaryKey @ColumnInfo(name = "hike_id") val hikeId: String,
    /** New for every filing, and the session's `clientRecordVersion`, so a newer line replaces an older one. */
    @ColumnInfo(name = "version") val version: Long,
    /** Health Connect does not yet match the hike: a first write, an edit, or a deletion is still owed. */
    @ColumnInfo(name = "is_owed") val isOwed: Boolean,
    /** Health Connect was asked to write this hike, so it may hold a session to replace or remove. */
    @ColumnInfo(name = "was_asked") val wasAsked: Boolean,
    /** Records a write may have left behind. Stable bits: exercise 1, distance 2, gain 4, embedded route 8. */
    @ColumnInfo(name = "possible_records", defaultValue = "0") val possibleRecords: Int = 0,
    /** Only acknowledged writes can authorize a replacement ahead of the session. */
    @ColumnInfo(name = "confirmed_records", defaultValue = "0") val confirmedRecords: Int = 0,
    /** The subset still owed this version, or null until its first attempt. */
    @ColumnInfo(name = "pending_records") val pendingRecords: Int? = null
)
