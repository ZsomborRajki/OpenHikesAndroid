package app.openhikes.wear.ui

/**
 * Leaf tags for the watch screen's tests.
 */
object WatchTestTags {
    const val CLOCK = "watch_phone_recording_clock"
    const val DISTANCE = "watch_phone_recording_distance"
    const val PRIMARY_BUTTON = "watch_phone_recording_primary"
    const val STOP_BUTTON = "watch_phone_recording_stop"
    const val REFUSAL = "watch_phone_recording_refusal"
    const val STOP_CONFIRM = "watch_phone_recording_stop_confirm"

    const val PHONE_HIKE = "watch_home_phone_hike"
    const val FOLLOWING = "watch_home_following"
    const val TRAILS_EMPTY = "watch_home_trails_empty"
    const val FOLLOW_BUTTON = "watch_trail_follow"
    const val REMOVE_BUTTON = "watch_trail_remove"
    const val REMOVE_CONFIRM = "watch_trail_remove_confirm"
    const val PERMISSION_NOTE = "watch_trail_permission_note"
    const val FOLLOW_STATUS = "watch_follow_status"
    const val FOLLOW_LEFT = "watch_follow_left"
    const val NEXT_JUNCTION = "watch_follow_next_junction"
    const val JUNCTION_CUE = "watch_follow_junction_cue"
    const val STOP_FOLLOWING = "watch_follow_stop"

    fun trailRow(hikeId: String): String = "watch_home_trail_$hikeId"
}
