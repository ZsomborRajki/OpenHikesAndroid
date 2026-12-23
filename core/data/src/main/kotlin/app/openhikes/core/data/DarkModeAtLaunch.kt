package app.openhikes.core.data

import android.content.Context
import android.content.res.Configuration
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleChoice
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The phone's dark mode as it was when the hiker last opened OpenHikes: what picks between the
 * light and the dark map ([MapStyleChoice]).
 *
 * The app's own theme follows the phone at once, but the map waits for the next launch: a phone
 * that turns dark at sunset must not swap the map under a hiker who is reading it.
 *
 * A pick made since the launch is drawn exactly as picked, even when the phone's theme has changed
 * since then, and is first held against the phone at the next launch.
 */
@Singleton
class DarkModeAtLaunch internal constructor(private val isDarkModeOn: () -> Boolean) {
    @Inject
    constructor(@ApplicationContext context: Context) : this({ context.isDarkModeOn() })

    private val launchState = MutableStateFlow(Launch(isDark = isDarkModeOn()))
    private var hasOpened = false

    internal val launch: StateFlow<Launch> = launchState.asStateFlow()

    /** What the map starts as until the hiker's settings are read: the default map of this launch. */
    val defaultMapStyleId: String
        get() = MapStyleCatalog.defaultFor(launchState.value.isDark).id

    /** The hiker opened the app: its first screen came up new, or they tapped its icon again. */
    fun onAppOpened() {
        hasOpened = true
        launchState.value = Launch(isDark = isDarkModeOn())
    }

    /**
     * Android rebuilt the app's screen. That is a launch only in a process that has shown none yet:
     * the app was closed for its memory and the hiker came back to it.
     */
    fun onScreenRestored() {
        if (!hasOpened) onAppOpened()
    }

    /**
     * Notes a pick made now, before it is saved, so that it is drawn as picked once it is. The picks
     * before it are kept: one of them is still the saved one until then, and stays it if saving fails.
     */
    internal fun pick(styleId: (darkMode: Boolean) -> String): MapStyleChoice {
        val isDark = isDarkModeOn()
        val choice = MapStyleChoice(styleId = styleId(isDark), pickedInDarkMode = isDark)
        launchState.update { it.copy(pickedSince = it.pickedSince + choice) }
        return choice
    }

    internal data class Launch(val isDark: Boolean, val pickedSince: Set<MapStyleChoice> = emptySet()) {
        fun styleId(stored: MapStyleChoice?): String = if (stored != null && stored in pickedSince) {
            stored.styleId
        } else {
            MapStyleChoice.styleIdAtLaunch(stored, isDark)
        }
    }
}

private fun Context.isDarkModeOn(): Boolean =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
