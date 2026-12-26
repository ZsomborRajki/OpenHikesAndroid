package app.openhikes.core.database

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Move the token in the very transaction that changes the hike, including imports and edits
 * made offline. Only tracked hikes have a row. A launch with nothing new can then compare
 * tokens without reading, decoding or hashing any route. Photos never move the token.
 */
internal object HikeRevisions : RoomDatabase.Callback() {
    override fun onCreate(db: SupportSQLiteDatabase) = install(db)

    fun install(db: SupportSQLiteDatabase) {
        for (table in listOf(
            "hikes",
            "hike_route_chunks",
            "hike_original_route_chunks",
            "hike_raw_route_chunks",
            "trail_points",
            "hike_walks"
        )) {
            val key = if (table == "hikes") "id" else "hike_id"
            for (event in listOf("INSERT", "UPDATE", "DELETE")) {
                val row = if (event == "DELETE") "OLD" else "NEW"
                val deleted = if (table == "hikes" && event == "DELETE") 1 else 0
                val operation = if (table == "hikes" && event == "UPDATE") {
                    // The local Commons prompt alone must never re-publish a retained photo album.
                    "UPDATE OF title, custom_name, distance_meters, duration_seconds, date_epoch_millis, " +
                        "tint_hex, route_width_dp, route_line_pattern_id, route_border_hex, is_recording, " +
                        "auto_follow_enabled, track_description, author, keywords, route_point_count, " +
                        "route_edit_json, surface_meters_json, difficulty_meters_json, " +
                        "imported_from_listing_id, raw_route_point_count"
                } else {
                    event
                }
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS revision_${table}_$event AFTER $operation ON $table " +
                        "BEGIN UPDATE hike_revisions SET revision = hex(randomblob(16)), deleted = $deleted " +
                        "WHERE hike_id = $row.$key; END"
                )
            }
        }
    }
}
