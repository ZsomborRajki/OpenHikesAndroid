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
