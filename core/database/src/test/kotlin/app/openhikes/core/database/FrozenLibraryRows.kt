package app.openhikes.core.database

/**
 * A hike, its walk, and its device-local state, written with the SQL of the frozen schemas
 * (portable version 9, device-local version 4) as a phone that installed the first tester build
 * holds them. Never rewritten for a newer schema: these rows are what a migration has to carry.
 */
internal object FrozenLibraryRows {
    const val HIKE_ID = "frozen-hike"
    const val HIKE_TITLE = "Thumsee Loop"
    const val HIKE_DISTANCE_METERS = 4200.5
    const val CLIMB_METERS = 312.0

    const val INSERT_HIKE =
        "INSERT INTO hikes (id, title, distance_meters, date_epoch_millis, tint_hex, route_width_dp, " +
            "route_line_pattern_id, route_border_hex, is_recording, auto_follow_enabled, route_point_count, " +
            "commons_photos_asked) VALUES ('$HIKE_ID', '$HIKE_TITLE', $HIKE_DISTANCE_METERS, 1700000000000, " +
            "'#D85A17', 5.0, 'solid', '#FFFFFFFF', 0, 1, 0, 0)"

    const val INSERT_WALK =
        "INSERT INTO hike_walks (id, hike_id, started_at_epoch_millis, ended_at_epoch_millis, distance_meters, " +
            "duration_seconds, covered_intervals_json, furthest_distance_meters, route_distance_meters, " +
            "end_reason_id) VALUES ('frozen-walk', '$HIKE_ID', 1700000000000, 1700003600000, " +
            "$HIKE_DISTANCE_METERS, 3600.0, '[]', $HIKE_DISTANCE_METERS, $HIKE_DISTANCE_METERS, 'recorded')"

    const val INSERT_LOCAL_STATE =
        "INSERT INTO hike_local_state (hike_id, climb_meters, owns_recording_draft, auto_saved_tile_keys_json) " +
            "VALUES ('$HIKE_ID', $CLIMB_METERS, 0, '[]')"
}
