package app.openhikes.core.common.weather

import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDailyPolicy
import app.openhikes.core.model.WeatherHourlyPolicy
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenMeteoResponseDecoderTest {
    @Test
    fun decodesFullOpenMeteoPayloadIntoSnapshotWithHoursDaysDaylightAndUnavailableAlerts() {
        val currentSec = 1_750_000_000L // 2025-06-15T15:06:40Z
        val dayStartSec = 1_749_938_400L // 2025-06-15T00:00:00+02:00 (Europe/Berlin)
        val firstSunriseSec = dayStartSec + 18_600L
        val firstSunsetSec = dayStartSec + 76_200L
        val snapshot = OpenMeteoResponseDecoder.decode(fullOpenMeteoPayload(currentSec, dayStartSec))

        assertThat(snapshot.icon).isEqualTo(WeatherIcon.PARTLY_CLOUDY_DAY)
        assertThat(snapshot.conditionCode).isEqualTo(WeatherConditionCode.PARTLY_CLOUDY)
        assertThat(snapshot.temperatureCelsius).isWithin(1e-6).of(12.4)
        assertThat(snapshot.forecastTimeZoneId).isEqualTo("Europe/Berlin")
        assertThat(snapshot.alerts).isEqualTo(WeatherAlerts.Unavailable)
        assertThat(snapshot.conditions.apparentTemperatureCelsius).isWithin(1e-6).of(10.5)
        assertThat(snapshot.conditions.dewPointCelsius).isWithin(1e-6).of(6.0)
        assertThat(snapshot.conditions.humidityFraction).isWithin(1e-6).of(0.72)
        assertThat(snapshot.conditions.visibilityMeters).isWithin(1e-6).of(14_000.0)
        assertThat(snapshot.conditions.uvIndex?.value).isEqualTo(4)
        assertThat(snapshot.conditions.uvIndex?.category).isEqualTo(WeatherUvCategory.MODERATE)
        assertThat(snapshot.conditions.precipitationMmPerHour).isWithin(1e-6).of(1.0)
        assertThat(snapshot.conditions.wind?.gustMetersPerSecond).isWithin(1e-6).of(6.2)

        assertThat(snapshot.hourly).hasSize(WeatherHourlyPolicy.HORIZON)
        assertThat(snapshot.days).hasSize(WeatherDailyPolicy.HORIZON)
        assertThat(snapshot.daylight).isNotNull()
        assertThat(snapshot.daylight!!.sunriseEpochMillis).isEqualTo(firstSunriseSec * 1_000L)
        assertThat(snapshot.daylight!!.civilDuskEpochMillis).isGreaterThan(firstSunsetSec * 1_000L)
    }

    private fun fullOpenMeteoPayload(currentSec: Long, dayStartSec: Long): String {
        val hourlyTimes = (0 until 16).map { currentSec - 3600L + it * 3600L }
        val hourlyTemps = (0 until 16).map { 10.0 + it }
        val hourlyDew = (0 until 16).map { 6.0 }
        val hourlyPop = (0 until 16).map { if (it == 3) 65.0 else 0.0 }
        val hourlyCodes = (0 until 16).map { if (it == 3) 61 else 2 }
        val hourlyVis = (0 until 16).map { 14_000.0 }
        val hourlyUv = (0 until 16).map { 4.2 }
        val hourlyIsDay = (0 until 16).map { 1 }
        val dailyTimes = (0 until 8).map { dayStartSec + it * 86_400L }
        val dailyCodes = (0 until 8).map { if (it == 2) 63 else 1 }
        val dailyMax = (0 until 8).map { 18.0 + it }
        val dailyMin = (0 until 8).map { 8.0 + it }
        val dailySunrise = (0 until 8).map { dayStartSec + it * 86_400L + 18_600L }
        val dailySunset = (0 until 8).map { dayStartSec + it * 86_400L + 76_200L }
        val dailyPop = (0 until 8).map { if (it == 2) 75.0 else 10.0 }
        return """
            {
              "latitude": 47.674,
              "longitude": 13.019,
              "timezone": "Europe/Berlin",
              "utc_offset_seconds": 7200,
              "current": {
                "time": $currentSec,
                "interval": 900,
                "temperature_2m": 12.4,
                "relative_humidity_2m": 72.0,
                "apparent_temperature": 10.5,
                "is_day": 1,
                "precipitation": 0.25,
                "weather_code": 2,
                "cloud_cover": 45.0,
                "pressure_msl": 1013.2,
                "wind_speed_10m": 3.8,
                "wind_direction_10m": 315.0,
                "wind_gusts_10m": 6.2
              },
              "hourly": {
                "time": $hourlyTimes,
                "temperature_2m": $hourlyTemps,
                "dew_point_2m": $hourlyDew,
                "precipitation_probability": $hourlyPop,
                "weather_code": $hourlyCodes,
                "visibility": $hourlyVis,
                "uv_index": $hourlyUv,
                "is_day": $hourlyIsDay
              },
              "daily": {
                "time": $dailyTimes,
                "weather_code": $dailyCodes,
                "temperature_2m_max": $dailyMax,
                "temperature_2m_min": $dailyMin,
                "sunrise": $dailySunrise,
                "sunset": $dailySunset,
                "precipitation_probability_max": $dailyPop
              }
            }
        """.trimIndent()
    }

    @Test
    fun omitsWindGustWhenNotAboveSustainedSpeedAndHandlesNullPolarSunriseSunset() {
        val currentSec = 1_750_000_000L
        val payload = """
            {
              "latitude": 69.65,
              "longitude": 18.96,
              "timezone": "Europe/Oslo",
              "current": {
                "time": $currentSec,
                "temperature_2m": 9.0,
                "relative_humidity_2m": 60.0,
                "is_day": 1,
                "weather_code": 0,
                "wind_speed_10m": 3.0,
                "wind_direction_10m": 180.0,
                "wind_gusts_10m": 3.1
              },
              "daily": {
                "time": [$currentSec],
                "weather_code": [0],
                "temperature_2m_max": [11.0],
                "temperature_2m_min": [6.0],
                "sunrise": [null],
                "sunset": [null],
                "precipitation_probability_max": [0.0]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)
        assertThat(snapshot.conditions.wind?.gustMetersPerSecond).isNull()
        assertThat(snapshot.daylight).isNotNull()
        assertThat(snapshot.daylight!!.hasDaylightTimes).isFalse()
        assertThat(snapshot.daylight!!.civilDuskEpochMillis).isNull()
    }

    @Test
    fun omitsDaylightWhenPolarNightReturnsMidnightSunriseAndSunsetPlaceholders() {
        val midnightSec = 1_765_494_000L // 2025-12-12T00:00:00+01:00 (Tromsø polar night)
        val noonSec = midnightSec + 43_200L
        val payload = """
            {
              "latitude": 69.65,
              "longitude": 18.96,
              "timezone": "Europe/Oslo",
              "utc_offset_seconds": 3600,
              "current": {
                "time": $noonSec,
                "interval": 900,
                "temperature_2m": -3.0,
                "relative_humidity_2m": 80.0,
                "is_day": 0,
                "precipitation": 0.25,
                "weather_code": 71,
                "wind_speed_10m": 4.0,
                "wind_direction_10m": 90.0
              },
              "daily": {
                "time": [$midnightSec],
                "weather_code": [71],
                "temperature_2m_max": [-2.0],
                "temperature_2m_min": [-5.0],
                "sunrise": [$midnightSec],
                "sunset": [$midnightSec],
                "precipitation_probability_max": [40.0]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)
        assertThat(snapshot.conditions.precipitationMmPerHour).isWithin(1e-6).of(1.0)
        assertThat(snapshot.daylight).isNotNull()
        assertThat(snapshot.daylight!!.sunriseEpochMillis).isNull()
        assertThat(snapshot.daylight!!.sunsetEpochMillis).isNull()
        assertThat(snapshot.daylight!!.civilDuskEpochMillis).isNull()
        assertThat(snapshot.daylight!!.hasDaylightTimes).isFalse()
    }

    @Test
    fun normalizesDailyBoundariesAcrossAutumnAndSpringDstTransitions() {
        val berlin = java.time.ZoneId.of("Europe/Berlin")
        // Autumn fall-back: Sat Oct 24, Sun Oct 25 (DST ends at 03:00 -> 02:00), Mon Oct 26, 2026.
        // Request happens on Sat Oct 24 in CEST (+02:00 = 7200s); Open-Meteo uses +02:00 for all daily.time entries.
        val satStartSec = java.time.LocalDate.of(2026, 10, 24).atStartOfDay(berlin).toEpochSecond()
        val autumnRawTimes = listOf(satStartSec, satStartSec + 86_400L, satStartSec + 2 * 86_400L)
        val autumnSnapshot = OpenMeteoResponseDecoder.decode(
            dstPayload(currentSec = satStartSec + 36_000L, utcOffsetSec = 7200, dailyTimes = autumnRawTimes)
        )

        val expectedMonAutumn = java.time.LocalDate.of(2026, 10, 26).atStartOfDay(berlin).toInstant().toEpochMilli()
        assertThat(
            autumnSnapshot.days.map {
                java.time.Instant.ofEpochMilli(it.epochMillis).atZone(berlin).toLocalDate()
            }
        )
            .containsExactly(
                java.time.LocalDate.of(2026, 10, 24),
                java.time.LocalDate.of(2026, 10, 25),
                java.time.LocalDate.of(2026, 10, 26)
            )
            .inOrder()
        assertThat(autumnSnapshot.days[2].epochMillis).isEqualTo(expectedMonAutumn)

        // At Sunday 23:15 CET (after clock fall-back), WeatherToday must still select Sunday (index 1), not Monday.
        val sunLateEveningMillis = java.time.ZonedDateTime.of(
            2026,
            10,
            25,
            23,
            15,
            0,
            0,
            berlin
        ).toInstant().toEpochMilli()
        val today = app.openhikes.core.model.WeatherToday.resolve(
            week = autumnSnapshot.days,
            asOfEpochMillis = sunLateEveningMillis,
            readingTakenAtEpochMillis = autumnSnapshot.capturedAtEpochMillis,
            zoneId = berlin
        )
        assertThat(today?.day?.epochMillis).isEqualTo(autumnSnapshot.days[1].epochMillis)

        // Spring forward: Sat Mar 28, Sun Mar 29 (DST starts at 02:00 -> 03:00), Mon Mar 30, 2026 (CET +01:00 = 3600s).
        val springStartSec = java.time.LocalDate.of(2026, 3, 28).atStartOfDay(berlin).toEpochSecond()
        val springRawTimes = listOf(springStartSec, springStartSec + 86_400L, springStartSec + 2 * 86_400L)
        val springSnapshot = OpenMeteoResponseDecoder.decode(
            dstPayload(currentSec = springStartSec + 36_000L, utcOffsetSec = 3600, dailyTimes = springRawTimes)
        )
        val expectedMonSpring = java.time.LocalDate.of(2026, 3, 30).atStartOfDay(berlin).toInstant().toEpochMilli()
        assertThat(springSnapshot.days[2].epochMillis).isEqualTo(expectedMonSpring)
    }

    private fun dstPayload(currentSec: Long, utcOffsetSec: Int, dailyTimes: List<Long>): String {
        val ones = List(dailyTimes.size) { 1 }
        val highs = List(dailyTimes.size) { 15.0 + it }
        val lows = List(dailyTimes.size) { 6.0 + it }
        val rises = dailyTimes.map { it + 25_200L }
        val sets = dailyTimes.map { it + 61_200L }
        val pops = List(dailyTimes.size) { 10.0 }
        return """
            {
              "latitude": 52.52,
              "longitude": 13.405,
              "timezone": "Europe/Berlin",
              "utc_offset_seconds": $utcOffsetSec,
              "current": { "time": $currentSec, "interval": 900, "temperature_2m": 11.0, "is_day": 1, "weather_code": 1 },
              "daily": {
                "time": $dailyTimes,
                "weather_code": $ones,
                "temperature_2m_max": $highs,
                "temperature_2m_min": $lows,
                "sunrise": $rises,
                "sunset": $sets,
                "precipitation_probability_max": $pops
              }
            }
        """.trimIndent()
    }

    @Test
    fun missingKeysKeepValidTimeAndTemperatureWithoutInventingConditionsOrMeasurements() {
        val snapshot = OpenMeteoResponseDecoder.decode(
            """{"current":{"time":1750000000,"temperature_2m":12.4}}"""
        )

        assertThat(snapshot.capturedAtEpochMillis).isEqualTo(1_750_000_000_000L)
        assertThat(snapshot.temperatureCelsius).isWithin(1e-6).of(12.4)
        assertThat(snapshot.conditionCode).isNull()
        assertThat(snapshot.icon).isNull()
        assertThat(snapshot.isDaylight).isNull()
        assertThat(snapshot.conditions.apparentTemperatureCelsius).isNull()
        assertThat(snapshot.conditions.dewPointCelsius).isNull()
        assertThat(snapshot.conditions.humidityFraction).isNull()
        assertThat(snapshot.conditions.cloudCoverFraction).isNull()
        assertThat(snapshot.conditions.pressureHpa).isNull()
        assertThat(snapshot.conditions.uvIndex).isNull()
        assertThat(snapshot.conditions.visibilityMeters).isNull()
        assertThat(snapshot.conditions.precipitationMmPerHour).isNull()
        assertThat(snapshot.conditions.wind).isNull()
        assertThat(snapshot.hourly).isEmpty()
        assertThat(snapshot.days).isEmpty()
        assertThat(snapshot.daylight).isNull()
    }

    @Test
    fun explicitNullsAndShortHourlyArraysPreserveOnlyRealValuesAndDoNotInferDewPointOrClearSky() {
        val t0 = 1_750_000_000L
        val payload = """
            {
              "timezone": "Europe/Berlin",
              "utc_offset_seconds": 7200,
              "current": {
                "time": ${t0 + 7_200L}, "interval": 900, "temperature_2m": 15.2,
                "relative_humidity_2m": null, "apparent_temperature": null, "is_day": null,
                "precipitation": null, "weather_code": null, "cloud_cover": null,
                "pressure_msl": 1011.5, "wind_speed_10m": 4.0,
                "wind_direction_10m": null, "wind_gusts_10m": null
              },
              "hourly": {
                "time": [$t0, ${t0 + 3_600L}, ${t0 + 7_200L}, ${t0 + 10_800L}],
                "temperature_2m": [14.0, 14.8, 15.2], "dew_point_2m": [8.0, null],
                "precipitation_probability": [60.0, null], "weather_code": [61, null],
                "visibility": [12000.0], "uv_index": [5.0], "is_day": [1]
              },
              "daily": {
                "time": [1749938400, 1750024800], "weather_code": [null],
                "temperature_2m_max": [18.0, 19.0], "temperature_2m_min": [9.0, 10.0],
                "sunrise": [null, null], "sunset": [null, null],
                "precipitation_probability_max": [null]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)

        assertThat(snapshot.conditionCode).isNull()
        assertThat(snapshot.icon).isNull()
        assertThat(snapshot.isDaylight).isNull()
        assertThat(snapshot.conditions).isEqualTo(
            WeatherConditions(
                pressureHpa = 1011.5,
                wind = WeatherWind(speedMetersPerSecond = 4.0)
            )
        )
        assertThat(snapshot.hourly).hasSize(1)
        assertThat(snapshot.hourly[0].epochMillis).isEqualTo((t0 + 7_200L) * 1_000L)
        assertThat(snapshot.hourly[0].temperatureCelsius).isWithin(1e-6).of(15.2)
        assertThat(snapshot.hourly[0].icon).isNull()
        assertThat(snapshot.hourly[0].precipitationChance).isNull()
        assertThat(snapshot.days).hasSize(2)
        assertThat(snapshot.days.all { it.icon == null && it.precipitationChance == null }).isTrue()
    }

    @Test
    fun unrecognizedWeatherCodesBecomeNullInsteadOfOvercastOrClear() {
        val currentSec = 1_750_000_000L
        val payload = """
            {
              "timezone": "UTC",
              "current": {
                "time": $currentSec,
                "temperature_2m": 10.0,
                "is_day": 1,
                "weather_code": 999
              },
              "hourly": {
                "time": [$currentSec, ${currentSec + 3_600L}],
                "temperature_2m": [10.0, 11.0],
                "weather_code": [45, 4],
                "is_day": [1, 1]
              },
              "daily": {
                "time": [1749945600, 1750032000],
                "weather_code": [-1, 63],
                "temperature_2m_max": [14.0, 15.0],
                "temperature_2m_min": [6.0, 7.0]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)

        assertThat(snapshot.conditionCode).isNull()
        assertThat(snapshot.icon).isNull()
        assertThat(snapshot.hourly).hasSize(2)
        assertThat(snapshot.hourly[0].icon).isEqualTo(WeatherIcon.FOG)
        assertThat(snapshot.hourly[1].icon).isNull()
        assertThat(snapshot.days).hasSize(2)
        assertThat(snapshot.days[0].icon).isNull()
        assertThat(snapshot.days[1].icon).isEqualTo(WeatherIcon.RAIN)
    }

    @Test
    fun genuineClearCalmReadingPreservesMeasuredZeroesAndDaylightEstimation() {
        val currentSec = 1_750_000_000L
        val payload = """
            {
              "timezone": "UTC",
              "current": {
                "time": $currentSec,
                "interval": 900,
                "temperature_2m": 18.0,
                "relative_humidity_2m": 50.0,
                "apparent_temperature": 18.0,
                "is_day": 1,
                "precipitation": 0.0,
                "weather_code": 0,
                "cloud_cover": 0.0,
                "pressure_msl": 1020.0,
                "wind_speed_10m": 0.0,
                "wind_direction_10m": 0.0,
                "wind_gusts_10m": 0.0
              },
              "hourly": {
                "time": [$currentSec],
                "temperature_2m": [18.0],
                "precipitation_probability": [0.0],
                "weather_code": [0],
                "visibility": [0.0],
                "uv_index": [0.0],
                "is_day": [1]
              },
              "daily": {
                "time": [1749945600],
                "weather_code": [0],
                "temperature_2m_max": [22.0],
                "temperature_2m_min": [10.0],
                "precipitation_probability_max": [0.0]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)

        assertThat(snapshot.conditionCode).isEqualTo(WeatherConditionCode.CLEAR_SKY)
        assertThat(snapshot.icon).isEqualTo(WeatherIcon.CLEAR_DAY)
        assertThat(snapshot.conditions.cloudCoverFraction).isWithin(1e-6).of(0.0)
        assertThat(snapshot.conditions.precipitationMmPerHour).isWithin(1e-6).of(0.0)
        assertThat(snapshot.conditions.uvIndex).isEqualTo(WeatherUvIndex(0, WeatherUvCategory.LOW))
        assertThat(snapshot.conditions.visibilityMeters).isWithin(1e-6).of(0.0)
        assertThat(snapshot.conditions.wind).isEqualTo(
            WeatherWind(speedMetersPerSecond = 0.0, directionDegrees = 0.0, gustMetersPerSecond = null)
        )
        // Humidity IS present (50%) without hourly dew_point_2m, so dew point IS legitimately estimated.
        assertThat(snapshot.conditions.dewPointCelsius).isNotNull()
        assertThat(snapshot.hourly.single().icon).isEqualTo(WeatherIcon.CLEAR_DAY)
        assertThat(snapshot.hourly.single().precipitationChance).isWithin(1e-6).of(0.0)
        assertThat(snapshot.days.single().icon).isEqualTo(WeatherIcon.CLEAR_DAY)
        assertThat(snapshot.days.single().precipitationChance).isWithin(1e-6).of(0.0)
    }

    @Test
    fun todayWithoutHighOrLowStillDecidesDaylightInsteadOfTomorrow() {
        val currentSec = 1_750_000_000L // 2025-06-15T15:06:40Z
        val todaySec = 1_749_945_600L // 2025-06-15T00:00:00Z
        val tomorrowSec = todaySec + 86_400L
        val payload = """
            {
              "timezone": "UTC",
              "current": { "time": $currentSec, "temperature_2m": 18.0, "weather_code": 0 },
              "daily": {
                "time": [$todaySec, $tomorrowSec],
                "weather_code": [0, 0],
                "temperature_2m_max": [null, 22.0],
                "temperature_2m_min": [null, 10.0],
                "sunrise": [${todaySec + 14_400L}, ${tomorrowSec + 14_400L}],
                "sunset": [${todaySec + 72_000L}, ${tomorrowSec + 72_000L}]
              }
            }
        """.trimIndent()

        val snapshot = OpenMeteoResponseDecoder.decode(payload)

        assertThat(snapshot.daylight?.sunriseEpochMillis).isEqualTo((todaySec + 14_400L) * 1_000L)
        assertThat(snapshot.isDaylight).isTrue()
        assertThat(snapshot.icon).isEqualTo(WeatherIcon.CLEAR_DAY)
        assertThat(snapshot.days.map { it.epochMillis }).containsExactly(tomorrowSec * 1_000L)
    }

    @Test
    fun rejectsUnusableCoreReadingsWithMissingNullOrNonFiniteTimeOrTemperature() {
        val badPayloads = listOf(
            """{}""",
            """{"current":null}""",
            """{"current":{"temperature_2m":12.4}}""",
            """{"current":{"time":null,"temperature_2m":12.4}}""",
            """{"current":{"time":0,"temperature_2m":12.4}}""",
            """{"current":{"time":1750000000}}""",
            """{"current":{"time":1750000000,"temperature_2m":null}}""",
            """{"current":{"time":1750000000,"temperature_2m":NaN}}"""
        )
        for (bad in badPayloads) {
            assertThrows(IllegalArgumentException::class.java) {
                OpenMeteoResponseDecoder.decode(bad)
            }
        }
    }
}
