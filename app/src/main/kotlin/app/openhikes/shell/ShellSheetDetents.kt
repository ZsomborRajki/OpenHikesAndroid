package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.openhikes.core.ui.navigation.OpenHikesRoute
import java.io.Serializable

/** The height the sheet had when the forecast [route] opened over it. */
internal data class ForecastDetent(val route: String, val before: SheetDetent) : Serializable {
    private companion object {
        const val serialVersionUID = 1L
    }
}

/** The heights the sheet had before screens that set their own, to give back as those close. */
@Stable
internal class SheetDetentMemory(
    val beforeSettingsState: MutableState<SheetDetent?>,
    val beforeMapModesState: MutableState<SheetDetent?>,
    beforeForecastsState: MutableState<List<ForecastDetent>>
) {
    /** One for each open forecast, oldest first: a warning's can open over another. */
    var beforeForecasts: List<ForecastDetent> by beforeForecastsState
        private set

    /** Remembers that [forecast] opened over the sheet at height [from]. */
    fun onForecastOpened(forecast: OpenHikesRoute, from: SheetDetent) {
        val route = forecast.toString()
        beforeForecasts = beforeForecasts.filterNot { it.route == route } + ForecastDetent(route, from)
    }

    fun remembers(forecast: OpenHikesRoute): Boolean = beforeForecasts.any { it.route == forecast.toString() }

    /**
     * Forgets the forecasts that left [backStack] and answers the height to go back to, or `null`
     * when none did or a newer forecast is still open over it. That one then goes back to the
     * height of the one that closed under it.
     */
    fun onForecastsClosed(backStack: List<Any>): SheetDetent? {
        if (beforeForecasts.isEmpty()) return null
        val open = backStack.mapTo(HashSet()) { it.toString() }
        var closedBefore: SheetDetent? = null
        val standing = mutableListOf<ForecastDetent>()
        for (forecast in beforeForecasts) {
            val before = closedBefore ?: forecast.before
            if (forecast.route in open) {
                standing += forecast.copy(before = before)
                closedBefore = null
            } else {
                closedBefore = before
            }
        }
        beforeForecasts = standing
        return closedBefore
    }
}

@Composable
internal fun rememberSheetDetentMemory(): SheetDetentMemory {
    val beforeSettingsState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val beforeMapModesState = rememberSaveable { mutableStateOf<SheetDetent?>(null) }
    val beforeForecastsState = rememberSaveable { mutableStateOf(emptyList<ForecastDetent>()) }
    return remember(beforeSettingsState, beforeMapModesState, beforeForecastsState) {
        SheetDetentMemory(beforeSettingsState, beforeMapModesState, beforeForecastsState)
    }
}
