package app.openhikes.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.ui.navigation.PlaceWeatherRoute

/**
 * Opens the screens something outside the shell asks for: Trail Maker for the *Make a trail*
 * launcher shortcut, as the home chip does, and the forecast for a tapped weather warning.
 */
@Composable
internal fun OpenScreensOnRequest(
    requests: ShellExternalNavRequests,
    onOpenTrailMaker: () -> Unit,
    onOpenForecast: (OpenedWeatherWarning) -> Unit
) {
    val currentOnOpenTrailMaker by rememberUpdatedState(onOpenTrailMaker)
    val currentOnOpenForecast by rememberUpdatedState(onOpenForecast)
    LaunchedEffect(requests.openTrailMakerRequestCount) {
        if (requests.openTrailMakerRequestCount > 0) currentOnOpenTrailMaker()
    }
    LaunchedEffect(requests.openWarningRequest) {
        val request = requests.openWarningRequest ?: return@LaunchedEffect
        // The composition may still hold the previous request when the activity restarts.
        if (!request.isCurrent()) return@LaunchedEffect
        currentOnOpenForecast(request.warning)
        request.onShown()
    }
}

/**
 * Shows the forecast where a tapped weather [warning] was checked, at half height as every
 * forecast opens, over the screen already open: Back returns there, a recording or a half-filled
 * form included.
 */
internal fun ShellNavControllers.openForecast(
    warning: OpenedWeatherWarning,
    exitSearch: () -> Unit,
    clearFocus: () -> Unit
) {
    val checkedAt = warning.origin.coordinate
    val route = PlaceWeatherRoute(warning.placeName.orEmpty(), checkedAt.latitude, checkedAt.longitude, warning)
    clearFocus()
    val detentBefore = sheetDetent
    returnToOrOpen(route, exitSearch)
    // A screen over an open forecast that asks before it closes stays up, at its own height.
    if (navigator.currentRoute != route) return
    if (!detentMemory.remembers(route)) detentMemory.onForecastOpened(route, from = detentBefore)
    sheetDetent = SheetDetent.HALF
}
