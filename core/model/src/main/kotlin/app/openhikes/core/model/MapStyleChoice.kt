package app.openhikes.core.model

import kotlinx.serialization.Serializable

/**
 * The map style the hiker picked, and whether the phone was in dark mode as they picked it.
 *
 * The second half tells a pick made against the phone's theme from one that went along with it. A
 * dark map picked on a light phone is what the hiker wants on a light phone, and stays. A dark map
 * picked on a dark phone makes way for its light counterpart once the phone turns light.
 *
 * @property pickedInDarkMode `null` for a pick saved before this was kept. It is taken to have gone
 *   along with the phone's theme, so it follows the phone until the hiker picks again.
 */
@Serializable
data class MapStyleChoice(val styleId: String, val pickedInDarkMode: Boolean? = null) {
    companion object {
        /**
         * The style a launch opens with on a phone whose dark mode is [darkMode]: the default map
         * of that theme while nothing was picked, or what was picked is no longer offered.
         */
        fun styleIdAtLaunch(choice: MapStyleChoice?, darkMode: Boolean): String {
            val picked = MapStyleCatalog.all.firstOrNull { it.id == choice?.styleId }
                ?: return MapStyleCatalog.defaultFor(darkMode).id
            return if (choice?.pickedInDarkMode == darkMode) {
                picked.id
            } else {
                MapStyleCatalog.counterpartFor(picked, darkMode).id
            }
        }
    }
}
