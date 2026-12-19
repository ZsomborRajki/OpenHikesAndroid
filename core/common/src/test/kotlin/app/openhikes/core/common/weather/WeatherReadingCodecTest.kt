package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.StoredWeatherReading
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherAlerts
import app.openhikes.core.model.WeatherConditionCode
import app.openhikes.core.model.WeatherConditions
import app.openhikes.core.model.WeatherDaySummary
import app.openhikes.core.model.WeatherDaylight
import app.openhikes.core.model.WeatherHourSummary
import app.openhikes.core.model.WeatherIcon
import app.openhikes.core.model.WeatherSnapshot
import app.openhikes.core.model.WeatherSubject
import app.openhikes.core.model.WeatherUvCategory
import app.openhikes.core.model.WeatherUvIndex
import app.openhikes.core.model.WeatherWind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherReadingCodecTest {
    private val sampleSnapshot = WeatherSnapshot(
        icon = WeatherIcon.RAIN,
        temperatureCelsius = 11.5,
        conditionCode = WeatherConditionCode.RAIN,
        isDaylight = true,
        capturedAtEpochMillis = 1_750_000_000_000L,
        conditions = WeatherConditions(
            apparentTemperatureCelsius = 9.5,
            dewPointCelsius = 8.0,
            humidityFraction = 0.85,
            cloudCoverFraction = 0.9,
            pressureHpa = 1004.5,
            uvIndex = WeatherUvIndex(2, WeatherUvCategory.LOW),
            visibilityMeters = 7_500.0,
            precipitationMmPerHour = 2.4,
            wind = WeatherWind(speedMetersPerSecond = 5.0, directionDegrees = 270.0, gustMetersPerSecond = 8.5)
        ),
        hourly = listOf(
            WeatherHourSummary(1_750_000_000_000L, WeatherIcon.RAIN, 11.5, 0.8)
        ),
        days = listOf(
            WeatherDaySummary(
                epochMillis = 1_749_938_400_000L,
                icon = WeatherIcon.RAIN,
                highTemperatureCelsius = 14.0,
                lowTemperatureCelsius = 8.0,
                precipitationChance = 0.8,
                sunriseEpochMillis = 1_749_957_000_000L,
                sunsetEpochMillis = 1_750_014_600_000L,
                civilDuskEpochMillis = 1_750_016_700_000L
            )
        ),
        daylight = WeatherDaylight(
            sunriseEpochMillis = 1_749_957_000_000L,
            sunsetEpochMillis = 1_750_014_600_000L,
            civilDuskEpochMillis = 1_750_016_700_000L,
            highTemperatureCelsius = 14.0,
            lowTemperatureCelsius = 8.0
        ),
        alerts = WeatherAlerts.Active(
            listOf(
                WeatherAlertSummary(
                    id = "w-1",
                    summary = "Heavy Rain Warning",
                    severity = WeatherAlertSeverity.SEVERE,
                    detailsUrl = "https://open-meteo.com",
                    source = "DWD",
                    endsAtEpochMillis = 1_750_020_000_000L,
                    replacesIds = listOf("w-0"),
                    languageTag = "de-DE"
                )
            )
        ),
        forecastTimeZoneId = "Europe/Berlin"
    )

    /** Warnings are always stored with where and when they were checked. */
    private fun StoredWeatherReading.withCheckOrigin() = copy(snapshot = snapshotFor(subject))

    @Test
    fun decodesWarningsCachedBeforeTheyCarriedAnEndOrEarlierIssues() {
        val subject = WeatherSubject.Me(GeoCoordinate(47.674, 13.019))
        val encoded = WeatherReadingCodec.encode(StoredWeatherReading(sampleSnapshot, subject))
        val newerFields = ""","endsAtEpochMillis":1750020000000,"replacesIds":["w-0"],"languageTag":"de-DE""""
        val older = encoded.replace(newerFields, "")
        assertThat(older).isNotEqualTo(encoded)

        val alert = WeatherReadingCodec.decode(older)?.snapshot?.alerts?.summaries?.single()

        assertThat(alert?.id).isEqualTo("w-1")
        assertThat(alert?.endsAtEpochMillis).isNull()
        assertThat(alert?.replacesIds).isEmpty()
        assertThat(alert?.languageTag).isNull()
    }

    @Test
    fun roundTripsMePlaceAndTrailSubjectsAndAllAlertStates() {
        val subjects = listOf(
            WeatherSubject.Me(GeoCoordinate(47.674, 13.019)),
            WeatherSubject.Place(GeoCoordinate(47.4979, 19.0402), "Budapest"),
            WeatherSubject.Trail(GeoCoordinate(47.674, 13.019), HikeId("hike-42"), "Thumsee Loop")
        )
        val alertStates = listOf(sampleSnapshot.alerts, WeatherAlerts.Clear, WeatherAlerts.Unavailable, null)

        for (subject in subjects) {
            for (alerts in alertStates) {
                val original = StoredWeatherReading(sampleSnapshot.copy(alerts = alerts), subject)
                val encoded = WeatherReadingCodec.encode(original)
                val decoded = WeatherReadingCodec.decode(encoded)
                assertThat(decoded).isEqualTo(original.withCheckOrigin())
            }
        }
    }

    @Test
    fun decodesReadingCachedBeforeFieldsBecameOptional() {
        // Every field the earlier codec wrote was required and non-null.
        val legacy = """
            {"iconKey":"rain","temperatureCelsius":11.5,"conditionKey":"rain","isDaylight":true,
             "capturedAtEpochMillis":1750000000000,"latitude":47.7,"longitude":12.8,"placeName":null,
             "subjectKind":"me","hikeId":null,"forecastTimeZoneId":"Europe/Berlin",
             "conditions":{"apparentCelsius":9.5,"dewPointCelsius":8.0,"humidityFraction":0.85,
              "cloudCoverFraction":0.9,"pressureHpa":1004.5,"uvIndexValue":2,"uvCategoryKey":"low",
              "visibilityMeters":7500.0,"precipitationMmPerHour":2.4,"windSpeedMps":5.0,
              "windDirectionDegrees":270.0,"windGustMps":null},
             "hourly":[{"epochMillis":1750000000000,"iconKey":"rain","temperatureCelsius":11.5,
              "precipitationChance":0.8}],
             "days":[{"epochMillis":1749938400000,"iconKey":"rain","highCelsius":14.0,"lowCelsius":8.0,
              "precipitationChance":0.8,"sun":{"sunriseEpochMillis":1749957000000,
              "sunsetEpochMillis":1750014600000,"civilDuskEpochMillis":1750016700000}}],
             "daylight":null,"alerts":null}
        """.trimIndent()

        val snapshot = WeatherReadingCodec.decode(legacy)?.snapshot

        assertThat(snapshot?.conditionCode).isEqualTo(WeatherConditionCode.RAIN)
        assertThat(snapshot?.isDaylight).isTrue()
        assertThat(snapshot?.conditions?.uvIndex).isEqualTo(WeatherUvIndex(2, WeatherUvCategory.LOW))
        assertThat(snapshot?.conditions?.wind).isEqualTo(
            WeatherWind(speedMetersPerSecond = 5.0, directionDegrees = 270.0, gustMetersPerSecond = null)
        )
        assertThat(snapshot?.hourly?.single()?.precipitationChance).isEqualTo(0.8)
        assertThat(snapshot?.days?.single()?.precipitationChance).isEqualTo(0.8)
    }

    @Test
    fun rejectsMalformedOrIncompletePayloadsCleanly() {
        assertThat(WeatherReadingCodec.decode("not-json")).isNull()
        assertThat(WeatherReadingCodec.decode("""{"iconKey":"clear_day"}""")).isNull()
    }

    @Test
    fun roundTripsPartialMissingFieldsWithNullMeasurements() {
        val partialSnapshot = WeatherSnapshot(
            icon = null,
            temperatureCelsius = 12.4,
            conditionCode = null,
            isDaylight = null,
            capturedAtEpochMillis = 1_750_000_000_000L,
            conditions = WeatherConditions(),
            hourly = listOf(
                WeatherHourSummary(
                    epochMillis = 1_750_000_000_000L,
                    icon = null,
                    temperatureCelsius = 12.4,
                    precipitationChance = null
                )
            ),
            days = listOf(
                WeatherDaySummary(
                    epochMillis = 1_749_938_400_000L,
                    icon = null,
                    highTemperatureCelsius = 16.0,
                    lowTemperatureCelsius = 8.0,
                    precipitationChance = null
                )
            ),
            alerts = WeatherAlerts.Unavailable
        )
        val partialReading = StoredWeatherReading(
            partialSnapshot,
            WeatherSubject.Me(GeoCoordinate(47.674, 13.019))
        )
        assertThat(WeatherReadingCodec.decode(WeatherReadingCodec.encode(partialReading)))
            .isEqualTo(partialReading.withCheckOrigin())
    }

    @Test
    fun roundTripsGenuineZeroCalmMeasurementsDistinctly() {
        val calmZeroSnapshot = WeatherSnapshot(
            icon = WeatherIcon.CLEAR_DAY,
            temperatureCelsius = 18.0,
            conditionCode = WeatherConditionCode.CLEAR_SKY,
            isDaylight = true,
            capturedAtEpochMillis = 1_750_000_000_000L,
            conditions = WeatherConditions(
                apparentTemperatureCelsius = 18.0,
                dewPointCelsius = 7.0,
                humidityFraction = 0.0,
                cloudCoverFraction = 0.0,
                pressureHpa = 1020.0,
                uvIndex = WeatherUvIndex(0, WeatherUvCategory.LOW),
                visibilityMeters = 0.0,
                precipitationMmPerHour = 0.0,
                wind = WeatherWind(speedMetersPerSecond = 0.0, directionDegrees = 0.0, gustMetersPerSecond = null)
            ),
            hourly = listOf(
                WeatherHourSummary(
                    epochMillis = 1_750_000_000_000L,
                    icon = WeatherIcon.CLEAR_DAY,
                    temperatureCelsius = 18.0,
                    precipitationChance = 0.0
                )
            ),
            days = listOf(
                WeatherDaySummary(
                    epochMillis = 1_749_938_400_000L,
                    icon = WeatherIcon.CLEAR_DAY,
                    highTemperatureCelsius = 20.0,
                    lowTemperatureCelsius = 10.0,
                    precipitationChance = 0.0
                )
            ),
            alerts = WeatherAlerts.Unavailable
        )
        val calmReading = StoredWeatherReading(
            calmZeroSnapshot,
            WeatherSubject.Place(GeoCoordinate(47.4979, 19.0402), "Budapest")
        )
        assertThat(WeatherReadingCodec.decode(WeatherReadingCodec.encode(calmReading)))
            .isEqualTo(calmReading.withCheckOrigin())
    }

    @Test
    fun rejectsUnusableOrCorruptedStoredReadings() {
        val base = StoredWeatherReading(sampleSnapshot, WeatherSubject.Me(GeoCoordinate(47.674, 13.019)))
        val encoded = WeatherReadingCodec.encode(base)
        val zeroTimestamp = WeatherReadingCodec.encode(
            base.copy(snapshot = sampleSnapshot.copy(capturedAtEpochMillis = 0L))
        )
        val nonFiniteTemp = encoded.replace("\"temperatureCelsius\":11.5", "\"temperatureCelsius\":NaN")
        val unknownIcon = encoded.replace("\"rain\"", "\"tornado_laser\"")
        val partialUv = encoded.replace("\"uvCategoryKey\":\"low\"", "\"uvCategoryKey\":null")

        assertThat(WeatherReadingCodec.decode(zeroTimestamp)).isNull()
        assertThat(WeatherReadingCodec.decode(nonFiniteTemp)).isNull()
        assertThat(WeatherReadingCodec.decode(unknownIcon)).isNull()
        assertThat(WeatherReadingCodec.decode(partialUv)).isNull()
    }

    @Test
    fun readsActiveWarningsCachedWithoutTheirOriginAsNotChecked() {
        // Earlier versions stored a fresh forecast at one point with warnings carried from a check
        // elsewhere and no record of where they came from, so they cannot be trusted for the point.
        val subject = WeatherSubject.Me(GeoCoordinate(39.74, -104.99))
        val legacy = WeatherReadingCodec.encode(StoredWeatherReading(sampleSnapshot, subject))
            .replace(Regex(""","alertOrigin":\{[^}]*\}"""), "")
        assertThat(legacy).doesNotContain("alertOrigin")
        assertThat(legacy).contains("w-1")

        val decoded = WeatherReadingCodec.decode(legacy)

        assertThat(decoded?.snapshot?.alerts).isNull()
        assertThat(decoded?.snapshot?.alertOrigin).isNull()
        assertThat(decoded?.snapshot?.temperatureCelsius).isEqualTo(sampleSnapshot.temperatureCelsius)
        assertThat(decoded?.snapshot?.hourly).isEqualTo(sampleSnapshot.hourly)
    }

    @Test
    fun roundTripsExplicitAlertOriginAndRejectsMalformedOrigin() {
        val origin = WeatherAlertOrigin(
            coordinate = GeoCoordinate(40.015, -105.27),
            checkedAtEpochMillis = 1_749_992_800_000L
        )
        val subject = WeatherSubject.Me(GeoCoordinate(40.016, -105.27))
        val withOrigin = StoredWeatherReading(sampleSnapshot.copy(alertOrigin = origin), subject)

        val encoded = WeatherReadingCodec.encode(withOrigin)
        assertThat(WeatherReadingCodec.decode(encoded)).isEqualTo(withOrigin)

        // An all-clear or "not watched" written before alertOrigin was always the reading's own check.
        val originField = Regex(""","alertOrigin":\{[^}]*\}""")
        for (ownCheck in listOf(WeatherAlerts.Clear, WeatherAlerts.Unavailable)) {
            val written = StoredWeatherReading(sampleSnapshot.copy(alerts = ownCheck), subject)
            val legacy = WeatherReadingCodec.encode(written).replace(originField, "")
            assertThat(legacy).doesNotContain("alertOrigin")
            val decodedLegacy = WeatherReadingCodec.decode(legacy)
            assertThat(decodedLegacy?.snapshot?.alerts).isEqualTo(ownCheck)
            assertThat(decodedLegacy?.effectiveAlertOrigin).isEqualTo(
                WeatherAlertOrigin(subject.coordinate, sampleSnapshot.capturedAtEpochMillis)
            )
        }

        // An unchecked snapshot never persists or restores a dangling alertOrigin.
        val unchecked = StoredWeatherReading(sampleSnapshot.copy(alerts = null, alertOrigin = origin), subject)
        assertThat(WeatherReadingCodec.decode(WeatherReadingCodec.encode(unchecked))?.snapshot?.alertOrigin).isNull()

        // Malformed alertOrigin payloads are rejected cleanly.
        val zeroCheckedAt = encoded.replace("1749992800000", "0")
        val badLatitude = encoded.replace("40.015", "190.0")
        assertThat(WeatherReadingCodec.decode(zeroCheckedAt)).isNull()
        assertThat(WeatherReadingCodec.decode(badLatitude)).isNull()
    }
}
