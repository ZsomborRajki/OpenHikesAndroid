package app.openhikes.feature.hikes

/** A switch in the hike sheet whose change is saved before it takes effect. */
enum class HikeControl {
    FOLLOW_TRAIL,
    PLACE_PINS
}

/** The buttons of the banner about a switch that did not save. */
enum class HikeControlSaveButton {
    RETRY,
    DISMISS
}

/** The failures shown when the button was tapped. Only Follow belongs to the hike generation. */
data class HikeControlSaveAction(
    val button: HikeControlSaveButton,
    val failedRequests: Map<HikeControl, Long>,
    val generation: Long?
)
