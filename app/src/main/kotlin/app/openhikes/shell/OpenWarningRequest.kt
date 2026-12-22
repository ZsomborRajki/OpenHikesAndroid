package app.openhikes.shell

import app.openhikes.core.model.OpenedWeatherWarning

/** A tapped weather [warning] whose forecast is to be opened, and whom to tell once it is ([onShown]). */
data class OpenWarningRequest(val warning: OpenedWeatherWarning, val onShown: (OpenedWeatherWarning) -> Unit)
