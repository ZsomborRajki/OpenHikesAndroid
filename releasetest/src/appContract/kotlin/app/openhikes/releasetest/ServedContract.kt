package app.openhikes.releasetest

/**
 * The app's own hosts and payloads the release journey's closed network ([ServedPlan]) answers,
 * copied from the app like [AppTestTags], and checked against it by `ReleaseJourneyContractTest`:
 * each host is the one the app asks, and each payload decodes, with the app's own decoder, to what
 * the journey then looks for on screen.
 */
object ServedHosts {
    /** The tile server (`VectorTileArchiveManifest.DEFAULT_SERVER_BASE_URL`): its manifest and vector tiles. */
    const val TILES = "tiles.openhikes.app"

    /** Open-Meteo's forecast (`HttpOpenMeteoWeatherDataSource.DEFAULT_ENDPOINT`). */
    const val FORECAST = "api.open-meteo.com"

    /** Every host the closed network answers; the build's journey certificate must name each. */
    val ALL: List<String> = listOf(TILES, FORECAST)
}

/**
 * The tile server's manifest as the closed network serves it: one basemap archive no real
 * manifest names, so the app asks for tiles from it only once it has decoded and adopted this one.
 */
object ServedManifest {
    const val PATH = "/manifest.json"

    /** `VectorTileArchiveManifest.CURRENT_VERSION`. */
    const val VERSION = 1

    /** Newer than any manifest the app carries or keeps, so the app adopts it. */
    const val REVISION = Int.MAX_VALUE

    const val BASEMAP_ARCHIVE = "release-journey-basemap"

    /** `OfflineCountryManifest.READABLE_SCHEMA`: a basemap of another schema is never drawn. */
    const val BASEMAP_SCHEMA = 4

    const val BASEMAP_MAXIMUM_ZOOM = 15

    val JSON: String =
        """{"version":$VERSION,"revision":$REVISION,""" +
            """"basemaps":[{"name":"$BASEMAP_ARCHIVE","schema":$BASEMAP_SCHEMA,"maximumZoom":$BASEMAP_MAXIMUM_ZOOM}]}"""
}

/**
 * Open-Meteo's forecast as the closed network serves it, with the keys the real answer carries
 * beside those the app reads, and the current hour stamped with the device's own time, as the
 * real server's is.
 */
object ServedForecast {
    const val PATH = "/v1/forecast"

    const val TEMPERATURE_CELSIUS = 12.0

    /**
     * What the weather badge shows for [TEMPERATURE_CELSIUS] (`WeatherReadingFormatter
     * .formatTemperatureNarrow`): Celsius or Fahrenheit, as the device's units decide.
     */
    val BADGE_READINGS: Set<String> = setOf("12°", "54°")

    fun json(nowEpochSeconds: Long): String =
        """{"latitude":47.72,"longitude":12.83,"generationtime_ms":0.05,"utc_offset_seconds":3600,""" +
            """"timezone":"Europe/Berlin","timezone_abbreviation":"GMT+1","elevation":530.0,""" +
            """"current_units":{"time":"unixtime","interval":"seconds","temperature_2m":"°C"},""" +
            """"current":{"time":$nowEpochSeconds,"interval":900,"temperature_2m":$TEMPERATURE_CELSIUS,""" +
            """"is_day":1,"weather_code":1}}"""
}
