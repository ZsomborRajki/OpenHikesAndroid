package app.openhikes.core.model

/**
 * The phone's settings that count on the watch too, as the phone last had them.
 *
 * @property junctionWarningsEnabled `null` from a phone app from before it said so, which leaves the
 *   watch with what it last heard.
 * @property distanceUnit what the phone shows distances, heights and speeds in; `null` as for
 *   [junctionWarningsEnabled].
 */
data class WatchPhoneSettings(
    val autoPauseEnabled: Boolean,
    val junctionWarningsEnabled: Boolean?,
    val distanceUnit: DistanceUnit?
)
