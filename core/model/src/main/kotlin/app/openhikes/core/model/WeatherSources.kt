package app.openhikes.core.model

/**
 * Seam for fetching a complete weather reading at a geographic coordinate.
 */
interface WeatherReadingSource {
    suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot

    /**
     * The whole reading at [coordinate], first handing [onForecast] the forecast alone as soon as it
     * is there while a slower part of the reading (official warnings) is still on its way, so the
     * forecast is shown without waiting for it. The early forecast carries `null` warnings, meaning
     * "not checked yet". A source with nothing to wait for never calls [onForecast].
     */
    suspend fun fetchReading(
        coordinate: GeoCoordinate,
        onForecast: suspend (WeatherSnapshot) -> Unit
    ): WeatherSnapshot = fetchReading(coordinate)

    /**
     * [reading] with the official warnings at [coordinate] asked for again, without another forecast,
     * after its own check failed. They are `null` when this one fails too; only cancellation throws.
     */
    suspend fun recheckWarnings(reading: WeatherSnapshot, coordinate: GeoCoordinate): WeatherSnapshot =
        reading.withoutAlerts()
}

/**
 * Resolves the town to show above a forecast.
 */
interface WeatherPlaceNameSource {
    suspend fun resolvePlace(coordinate: GeoCoordinate): WeatherPlaceDescription?
}

/**
 * Seam for asking an issuing authority which official weather warnings stand over a coordinate.
 *
 * Answers [WeatherAlerts.Unavailable] where no authority this source reads from covers the place,
 * [WeatherAlerts.Clear] where one does and has nothing standing, and throws when it could not ask,
 * so a failed check is never mistaken for either.
 */
interface WeatherAlertSource {
    suspend fun fetchAlerts(coordinate: GeoCoordinate): WeatherAlerts
}
