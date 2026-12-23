package app.openhikes.wear.ui

/**
 * Leaf tags for the watch screens' tests.
 */
object WatchTestTags {
    const val CLOCK = "watch_phone_recording_clock"
    const val DISTANCE = "watch_phone_recording_distance"
    const val PRIMARY_BUTTON = "watch_phone_recording_primary"
    const val STOP_BUTTON = "watch_phone_recording_stop"
    const val REFUSAL = "watch_phone_recording_refusal"
    const val STOP_CONFIRM = "watch_phone_recording_stop_confirm"

    const val RECORD_CLOCK = "watch_record_clock"
    const val RECORD_DISTANCE = "watch_record_distance"
    const val RECORD_CLIMB = "watch_record_climb"
    const val RECORD_AVERAGE_SPEED = "watch_record_average_speed"
    const val RECORD_PRIMARY = "watch_record_primary"
    const val RECORD_STOP = "watch_record_stop"
    const val RECORD_STOP_CONFIRM = "watch_record_stop_confirm"
    const val RECORD_START = "watch_record_start"
    const val RECORD_PERMISSION_NOTE = "watch_record_permission_note"
    const val RECORD_REFUSAL = "watch_record_refusal"
    const val RECORD_WAITING = "watch_record_waiting"
    const val RECORD_SERVICE_NOTE = "watch_record_service_note"
    const val RECORD_LOCATION_NOTE = "watch_record_location_note"
    const val RECORD_REJECTED = "watch_record_rejected"
    const val RECORD_RETRY_REJECTED = "watch_record_retry_rejected"
    const val RECORD_DISCARD_REJECTED = "watch_record_discard_rejected"
    const val RECORD_DISCARD_REJECTED_CONFIRM = "watch_record_discard_rejected_confirm"
    const val RECORD_DISCARD_REJECTED_DISMISS = "watch_record_discard_rejected_dismiss"
    const val RECORD_STORAGE_NOTE = "watch_record_storage_note"
    const val RECORD_CONTINUE = "watch_record_continue"
    const val RECORD_SAVE = "watch_record_save"
    const val RECORD_RETRY = "watch_record_retry"
    const val RECORD_DISCARD = "watch_record_discard"
    const val RECORD_DISCARD_CONFIRM = "watch_record_discard_confirm"
    const val RECORD_STATUS = "watch_record_status"
    const val RECORD_DONE = "watch_record_done"

    /** On the recording screen and on a trail. */
    const val LOCATION_OFF_NOTE = "watch_location_off_note"
    const val LOCATION_SETTINGS = "watch_location_settings"

    const val RECORD_HIKE = "watch_home_record_hike"
    const val PHONE_HIKE = "watch_home_phone_hike"
    const val FOLLOWING = "watch_home_following"
    const val TRAILS_EMPTY = "watch_home_trails_empty"
    const val FOLLOW_BUTTON = "watch_trail_follow"
    const val REMOVE_BUTTON = "watch_trail_remove"
    const val REMOVE_CONFIRM = "watch_trail_remove_confirm"
    const val REMOVE_FAILED = "watch_trail_remove_failed"
    const val PERMISSION_NOTE = "watch_trail_permission_note"
    const val FOLLOW_REFUSAL = "watch_trail_follow_refusal"
    const val FOLLOW_STATUS = "watch_follow_status"
    const val FOLLOW_LEFT = "watch_follow_left"
    const val NEXT_JUNCTION = "watch_follow_next_junction"
    const val JUNCTION_CUE = "watch_follow_junction_cue"
    const val STOP_FOLLOWING = "watch_follow_stop"

    const val OPEN_MAP = "watch_trail_open_map"
    const val TRAIL_MAP = "watch_trail_map"
    const val MAP_ACTION = "watch_trail_map_action"
    const val MAP_STATUS = "watch_trail_map_status"
    const val MAP_CREDIT = "watch_trail_map_credit"
    const val MAP_CREDITS = "watch_trail_map_credits"

    fun trailRow(hikeId: String): String = "watch_home_trail_$hikeId"
}
