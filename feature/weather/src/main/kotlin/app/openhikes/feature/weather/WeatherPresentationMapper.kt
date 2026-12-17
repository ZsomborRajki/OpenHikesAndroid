package app.openhikes.feature.weather

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.openhikes.core.designsystem.icon.OpenHikesIcons
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherIcon

/**
 * Maps provider-agnostic [WeatherIcon] and [WeatherConditionCode] values to Material Symbols
 * drawables and localized descriptions.
 */
object WeatherPresentationMapper {
    private val CONDITION_STRINGS: Map<WeatherConditionCode, Int> = mapOf(
        WeatherConditionCode.CLEAR_SKY to R.string.weather_cond_clear,
        WeatherConditionCode.MAINLY_CLEAR to R.string.weather_cond_mainly_clear,
        WeatherConditionCode.PARTLY_CLOUDY to R.string.weather_cond_partly_cloudy,
        WeatherConditionCode.OVERCAST to R.string.weather_cond_overcast,
        WeatherConditionCode.FOG to R.string.weather_cond_fog,
        WeatherConditionCode.FREEZING_FOG to R.string.weather_cond_freezing_fog,
        WeatherConditionCode.LIGHT_DRIZZLE to R.string.weather_cond_light_drizzle,
        WeatherConditionCode.DRIZZLE to R.string.weather_cond_drizzle,
        WeatherConditionCode.DENSE_DRIZZLE to R.string.weather_cond_dense_drizzle,
        WeatherConditionCode.FREEZING_DRIZZLE to R.string.weather_cond_freezing_drizzle,
        WeatherConditionCode.SLIGHT_RAIN to R.string.weather_cond_slight_rain,
        WeatherConditionCode.RAIN to R.string.weather_cond_rain,
        WeatherConditionCode.HEAVY_RAIN to R.string.weather_cond_heavy_rain,
        WeatherConditionCode.FREEZING_RAIN to R.string.weather_cond_freezing_rain,
        WeatherConditionCode.SLIGHT_SNOW to R.string.weather_cond_slight_snow,
        WeatherConditionCode.SNOW to R.string.weather_cond_snow,
        WeatherConditionCode.HEAVY_SNOW to R.string.weather_cond_heavy_snow,
        WeatherConditionCode.SNOW_GRAINS to R.string.weather_cond_snow_grains,
        WeatherConditionCode.RAIN_SHOWERS to R.string.weather_cond_rain_showers,
        WeatherConditionCode.HEAVY_RAIN_SHOWERS to R.string.weather_cond_heavy_rain_showers,
        WeatherConditionCode.SNOW_SHOWERS to R.string.weather_cond_snow_showers,
        WeatherConditionCode.THUNDERSTORM to R.string.weather_cond_thunderstorm,
        WeatherConditionCode.THUNDERSTORM_HAIL to R.string.weather_cond_thunderstorm_hail
    )

    @DrawableRes
    fun iconRes(icon: WeatherIcon): Int = when (icon) {
        WeatherIcon.CLEAR_DAY -> OpenHikesIcons.WbSunny
        WeatherIcon.CLEAR_NIGHT -> OpenHikesIcons.ClearNight
        WeatherIcon.PARTLY_CLOUDY_DAY -> OpenHikesIcons.PartlyCloudyDay
        WeatherIcon.PARTLY_CLOUDY_NIGHT -> OpenHikesIcons.PartlyCloudyNight
        WeatherIcon.OVERCAST -> OpenHikesIcons.Cloud
        WeatherIcon.FOG -> OpenHikesIcons.Foggy
        WeatherIcon.DRIZZLE, WeatherIcon.RAIN, WeatherIcon.HEAVY_RAIN -> OpenHikesIcons.Rainy
        WeatherIcon.SLEET, WeatherIcon.SNOW -> OpenHikesIcons.AcUnit
        WeatherIcon.STORM -> OpenHikesIcons.Thunderstorm
        WeatherIcon.WIND -> OpenHikesIcons.Air
    }

    @StringRes
    fun conditionStringRes(code: WeatherConditionCode?): Int =
        code?.let { CONDITION_STRINGS[it] } ?: R.string.weather_cond_unavailable
}
