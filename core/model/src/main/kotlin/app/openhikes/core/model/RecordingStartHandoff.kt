package app.openhikes.core.model

/**
 * Where a Start asked for outside the recording screen (a launcher shortcut, the Quick Settings
 * tile’s hand-off, an Assistant link) lands once OpenHikes is in the foreground.
 *
 * A recording always outranks a followed trail: one already under way is shown and never started
 * over, and a trail being followed is ended only after the hiker answers the question on screen.
 */
enum class RecordingStartHandoff {
    /** Nothing is recording or being followed, so the recording starts here, in the foreground. */
    START,

    /** A recording is under way, being restored, or being saved: it is shown instead. */
    SHOW_RECORDING,

    /** A trail is being followed: the hiker is asked whether to end it before recording. */
    CONFIRM_WALK_END
}
