package app.openhikes.core.model

/**
 * The phone's switches that count on the watch too, as the phone last had them.
 *
 * @property junctionWarningsEnabled `null` from a phone app from before it said so, which leaves the
 *   watch with what it last heard.
 */
data class WatchPhoneSettings(val autoPauseEnabled: Boolean, val junctionWarningsEnabled: Boolean?)
