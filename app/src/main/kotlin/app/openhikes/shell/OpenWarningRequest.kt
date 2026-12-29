package app.openhikes.shell

import app.openhikes.core.model.OpenedWeatherWarning

/** Check [isCurrent] just before opening the forecast, then acknowledge it with [onShown]. */
class OpenWarningRequest(val warning: OpenedWeatherWarning, val isCurrent: () -> Boolean, val onShown: () -> Unit)
