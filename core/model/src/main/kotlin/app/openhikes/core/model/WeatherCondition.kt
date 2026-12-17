package app.openhikes.core.model

/**
 * Sky and precipitation icon category rendered in the floating badge and forecast panels.
 */
enum class WeatherIcon(val storageKey: String) {
    CLEAR_DAY("clear_day"),
    CLEAR_NIGHT("clear_night"),
    PARTLY_CLOUDY_DAY("partly_cloudy_day"),
    PARTLY_CLOUDY_NIGHT("partly_cloudy_night"),
    OVERCAST("overcast"),
    FOG("fog"),
    DRIZZLE("drizzle"),
    RAIN("rain"),
    HEAVY_RAIN("heavy_rain"),
    SLEET("sleet"),
    SNOW("snow"),
    STORM("storm"),
    WIND("wind");

    fun toSkyCover(): WeatherSkyCover = when (this) {
        CLEAR_DAY, CLEAR_NIGHT -> WeatherSkyCover.CLEAR
        PARTLY_CLOUDY_DAY, PARTLY_CLOUDY_NIGHT -> WeatherSkyCover.PARTLY_CLOUDY
        OVERCAST, WIND -> WeatherSkyCover.OVERCAST
        FOG -> WeatherSkyCover.FOG
        DRIZZLE, RAIN, HEAVY_RAIN -> WeatherSkyCover.RAIN
        SLEET, SNOW -> WeatherSkyCover.SNOW
        STORM -> WeatherSkyCover.STORM
    }

    /**
     * Explicit day/night signal carried by sun- or moon-specific icons, or `null` when cloud cover
     * hides both and daylight must be determined from sunrise/sunset instants.
     */
    fun explicitDaylightOrNull(): Boolean? = when (this) {
        CLEAR_DAY, PARTLY_CLOUDY_DAY -> true
        CLEAR_NIGHT, PARTLY_CLOUDY_NIGHT -> false
        else -> null
    }

    companion object {
        fun fromStorageKey(key: String?): WeatherIcon? =
            if (key == null) null else entries.firstOrNull { it.storageKey == key }
    }
}

/**
 * WMO Weather Interpretation Code categories returned by Open-Meteo (WMO 4677).
 */
enum class WeatherConditionCode(val storageKey: String, val defaultDescription: String) {
    CLEAR_SKY("clear_sky", "Clear"),
    MAINLY_CLEAR("mainly_clear", "Mostly Clear"),
    PARTLY_CLOUDY("partly_cloudy", "Partly Cloudy"),
    OVERCAST("overcast", "Overcast"),
    FOG("fog", "Fog"),
    FREEZING_FOG("freezing_fog", "Freezing Fog"),
    LIGHT_DRIZZLE("light_drizzle", "Light Drizzle"),
    DRIZZLE("drizzle", "Drizzle"),
    DENSE_DRIZZLE("dense_drizzle", "Heavy Drizzle"),
    FREEZING_DRIZZLE("freezing_drizzle", "Freezing Drizzle"),
    SLIGHT_RAIN("slight_rain", "Light Rain"),
    RAIN("rain", "Rain"),
    HEAVY_RAIN("heavy_rain", "Heavy Rain"),
    FREEZING_RAIN("freezing_rain", "Freezing Rain"),
    SLIGHT_SNOW("slight_snow", "Light Snow"),
    SNOW("snow", "Snow"),
    HEAVY_SNOW("heavy_snow", "Heavy Snow"),
    SNOW_GRAINS("snow_grains", "Snow Grains"),
    RAIN_SHOWERS("rain_showers", "Rain Showers"),
    HEAVY_RAIN_SHOWERS("heavy_rain_showers", "Heavy Rain Showers"),
    SNOW_SHOWERS("snow_showers", "Snow Showers"),
    THUNDERSTORM("thunderstorm", "Thunderstorm"),
    THUNDERSTORM_HAIL("thunderstorm_hail", "Thunderstorm with Hail");

    fun icon(isDay: Boolean): WeatherIcon = when (this) {
        CLEAR_SKY -> if (isDay) WeatherIcon.CLEAR_DAY else WeatherIcon.CLEAR_NIGHT
        MAINLY_CLEAR, PARTLY_CLOUDY -> if (isDay) WeatherIcon.PARTLY_CLOUDY_DAY else WeatherIcon.PARTLY_CLOUDY_NIGHT
        OVERCAST -> WeatherIcon.OVERCAST
        FOG, FREEZING_FOG -> WeatherIcon.FOG
        LIGHT_DRIZZLE, DRIZZLE, DENSE_DRIZZLE -> WeatherIcon.DRIZZLE
        FREEZING_DRIZZLE, FREEZING_RAIN -> WeatherIcon.SLEET
        SLIGHT_RAIN, RAIN, RAIN_SHOWERS -> WeatherIcon.RAIN
        HEAVY_RAIN, HEAVY_RAIN_SHOWERS -> WeatherIcon.HEAVY_RAIN
        SLIGHT_SNOW, SNOW, HEAVY_SNOW, SNOW_GRAINS, SNOW_SHOWERS -> WeatherIcon.SNOW
        THUNDERSTORM, THUNDERSTORM_HAIL -> WeatherIcon.STORM
    }

    companion object {
        private const val WMO_CLEAR = 0
        private const val WMO_MAINLY_CLEAR = 1
        private const val WMO_PARTLY_CLOUDY = 2
        private const val WMO_OVERCAST = 3
        private const val WMO_FOG = 45
        private const val WMO_RIME_FOG = 48
        private const val WMO_LIGHT_DRIZZLE = 51
        private const val WMO_MODERATE_DRIZZLE = 53
        private const val WMO_DENSE_DRIZZLE = 55
        private const val WMO_LIGHT_FREEZING_DRIZZLE = 56
        private const val WMO_DENSE_FREEZING_DRIZZLE = 57
        private const val WMO_SLIGHT_RAIN = 61
        private const val WMO_MODERATE_RAIN = 63
        private const val WMO_HEAVY_RAIN = 65
        private const val WMO_LIGHT_FREEZING_RAIN = 66
        private const val WMO_HEAVY_FREEZING_RAIN = 67
        private const val WMO_SLIGHT_SNOW = 71
        private const val WMO_MODERATE_SNOW = 73
        private const val WMO_HEAVY_SNOW = 75
        private const val WMO_SNOW_GRAINS = 77
        private const val WMO_SLIGHT_RAIN_SHOWER = 80
        private const val WMO_MODERATE_RAIN_SHOWER = 81
        private const val WMO_VIOLENT_RAIN_SHOWER = 82
        private const val WMO_SLIGHT_SNOW_SHOWER = 85
        private const val WMO_HEAVY_SNOW_SHOWER = 86
        private const val WMO_THUNDERSTORM = 95
        private const val WMO_THUNDERSTORM_SLIGHT_HAIL = 96
        private const val WMO_THUNDERSTORM_HEAVY_HAIL = 99

        private val WMO_CODE_MAP: Map<Int, WeatherConditionCode> = mapOf(
            WMO_CLEAR to CLEAR_SKY,
            WMO_MAINLY_CLEAR to MAINLY_CLEAR,
            WMO_PARTLY_CLOUDY to PARTLY_CLOUDY,
            WMO_OVERCAST to OVERCAST,
            WMO_FOG to FOG,
            WMO_RIME_FOG to FREEZING_FOG,
            WMO_LIGHT_DRIZZLE to LIGHT_DRIZZLE,
            WMO_MODERATE_DRIZZLE to DRIZZLE,
            WMO_DENSE_DRIZZLE to DENSE_DRIZZLE,
            WMO_LIGHT_FREEZING_DRIZZLE to FREEZING_DRIZZLE,
            WMO_DENSE_FREEZING_DRIZZLE to FREEZING_DRIZZLE,
            WMO_SLIGHT_RAIN to SLIGHT_RAIN,
            WMO_MODERATE_RAIN to RAIN,
            WMO_HEAVY_RAIN to HEAVY_RAIN,
            WMO_LIGHT_FREEZING_RAIN to FREEZING_RAIN,
            WMO_HEAVY_FREEZING_RAIN to FREEZING_RAIN,
            WMO_SLIGHT_SNOW to SLIGHT_SNOW,
            WMO_MODERATE_SNOW to SNOW,
            WMO_HEAVY_SNOW to HEAVY_SNOW,
            WMO_SNOW_GRAINS to SNOW_GRAINS,
            WMO_SLIGHT_RAIN_SHOWER to RAIN_SHOWERS,
            WMO_MODERATE_RAIN_SHOWER to RAIN_SHOWERS,
            WMO_VIOLENT_RAIN_SHOWER to HEAVY_RAIN_SHOWERS,
            WMO_SLIGHT_SNOW_SHOWER to SNOW_SHOWERS,
            WMO_HEAVY_SNOW_SHOWER to SNOW_SHOWERS,
            WMO_THUNDERSTORM to THUNDERSTORM,
            WMO_THUNDERSTORM_SLIGHT_HAIL to THUNDERSTORM_HAIL,
            WMO_THUNDERSTORM_HEAVY_HAIL to THUNDERSTORM_HAIL
        )

        fun fromWmoCode(code: Int?): WeatherConditionCode? = code?.let { WMO_CODE_MAP[it] }

        fun fromStorageKey(key: String?): WeatherConditionCode? =
            if (key == null) null else entries.firstOrNull { it.storageKey == key }
    }
}
