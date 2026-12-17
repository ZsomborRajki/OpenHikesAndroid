package app.openhikes.core.model

/**
 * Seam for fetching a complete weather reading at a geographic coordinate.
 */
interface WeatherReadingSource {
    suspend fun fetchReading(coordinate: GeoCoordinate): WeatherSnapshot
}

/**
 * Seam for resolving a display city name and time zone for a forecast coordinate.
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
