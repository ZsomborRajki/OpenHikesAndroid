package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.ui.navigation.WeatherDetailRoute

/**
 * Opens the screens something outside the shell asks for: Trail Maker for the *Make a trail*
 * launcher shortcut, as the home chip does, and the forecast for a tapped weather warning.
 */
@Composable
internal fun OpenScreensOnRequest(
    requests: ShellExternalNavRequests,
    onOpenTrailMaker: () -> Unit,
    onOpenForecast: () -> Unit
) {
    OpenOnRequest(requests.openTrailMakerRequestCount, onOpenTrailMaker)
    OpenOnRequest(requests.openForecastRequestCount, onOpenForecast)
}

@Composable
private fun OpenOnRequest(requestCount: Int, onOpen: () -> Unit) {
    val currentOnOpen by rememberUpdatedState(onOpen)
    LaunchedEffect(requestCount) {
        if (requestCount > 0) currentOnOpen()
    }
}

/**
 * Shows the forecast for a tapped weather warning at the height its badge opens it at, over the
 * screen already open: Back returns there, a recording or a half-filled form included.
 */
internal fun ShellNavControllers.openForecast(exitSearch: () -> Unit, clearFocus: () -> Unit) {
    clearFocus()
    val detentBefore = detentBeforeWeather ?: sheetDetent
    returnToOrOpen(WeatherDetailRoute, exitSearch)
    // A screen over an open forecast that asks before it closes stays up, at its own height.
    if (navigator.currentRoute != WeatherDetailRoute) return
    detentBeforeWeather = detentBefore
    sheetDetent = SheetDetent.EXPANDED
}
