package app.openhikes.feature.hikes

/** A switch in the hike sheet whose change is saved before it takes effect. */
enum class HikeControl {
    FOLLOW_TRAIL,
    JUNCTION_WARNINGS,
    PLACE_PINS
}

/** The buttons of the banner about a switch that did not save. */
enum class HikeControlSaveAction {
    RETRY,
    DISMISS
}
