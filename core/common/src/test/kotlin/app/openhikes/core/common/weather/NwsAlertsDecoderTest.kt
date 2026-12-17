package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.OffsetDateTime
import org.junit.Assert.assertThrows
import org.junit.Test

class NwsAlertsDecoderTest {
    private val juneau = GeoCoordinate(latitude = 58.30194, longitude = -134.41972)

    @Test
    fun anEmptyAnswerIsAWatchedPlaceWithNothingStanding() {
        val body = """{"type":"FeatureCollection","features":[],"title":"Current watches"}"""

        assertThat(NwsAlertsDecoder.decode(body, juneau)).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun decodesIssuerGradeEndAndEarlierIssuesLinkingThePointForecastPage() {
        val alerts = NwsAlertsDecoder.decode(sampleBody(), juneau) as WeatherAlerts.Active
        val storm = alerts.alerts.first()

        assertThat(storm.id).isEqualTo("urn:oid:2.49.0.1.840.0.storm.002.1")
        assertThat(storm.summary).isEqualTo("Winter Storm Warning")
        assertThat(storm.severity).isEqualTo(WeatherAlertSeverity.SEVERE)
        assertThat(storm.source).isEqualTo("NWS Juneau AK")
        assertThat(storm.languageTag).isEqualTo("en-US")
        assertThat(storm.endsAtEpochMillis)
            .isEqualTo(OffsetDateTime.parse("2026-12-18T09:00:00-09:00").toInstant().toEpochMilli())
        assertThat(storm.replacesIds).containsExactly("urn:oid:2.49.0.1.840.0.storm.001.1")
        assertThat(storm.detailsUrl)
            .isEqualTo("https://forecast.weather.gov/MapClick.php?lat=58.3019&lon=-134.4197")

        // No `ends`: the message's own expiry bounds it. Unrecognised grade reads as unknown.
        val advisory = alerts.alerts[1]
        assertThat(advisory.severity).isEqualTo(WeatherAlertSeverity.UNKNOWN)
        assertThat(advisory.summary).isEqualTo("Special Weather Statement")
        assertThat(advisory.source).isEqualTo(NwsAlertsDecoder.DEFAULT_ISSUER)
        assertThat(advisory.endsAtEpochMillis)
            .isEqualTo(OffsetDateTime.parse("2026-12-17T12:00:00-09:00").toInstant().toEpochMilli())
    }

    @Test
    fun leavesOutTestsAndCancellations() {
        val alerts = NwsAlertsDecoder.decode(sampleBody(), juneau) as WeatherAlerts.Active

        assertThat(alerts.alerts.map { it.id }).containsExactly(
            "urn:oid:2.49.0.1.840.0.storm.002.1",
            "urn:oid:2.49.0.1.840.0.sps.001.1"
        ).inOrder()
    }

    @Test
    fun onlyTestsAndCancellationsStandingIsClear() {
        val body = """
            {"features":[
              {"properties":{"id":"t1","event":"Test Message","status":"Test","messageType":"Alert"}},
              {"properties":{"id":"c1","event":"Flood Watch","status":"Actual","messageType":"Cancel"}}
            ]}
        """.trimIndent()

        assertThat(NwsAlertsDecoder.decode(body, juneau)).isEqualTo(WeatherAlerts.Clear)
    }

    @Test
    fun anIssueReplacedByAnUpdateOrCancelledInTheSameAnswerNoLongerStands() {
        val body = """
            {"features":[
              {"properties":{"id":"w1","event":"Flood Warning","status":"Actual","messageType":"Alert"}},
              {"properties":{"id":"w2","event":"Flood Warning","status":"Actual","messageType":"Update",
                "references":[{"identifier":"w1"}]}},
              {"properties":{"id":"s1","event":"Wind Advisory","status":"Actual","messageType":"Alert"}},
              {"properties":{"id":"s2","event":"Wind Advisory","status":"Actual","messageType":"Cancel",
                "references":[{"identifier":"s1"}]}}
            ]}
        """.trimIndent()

        val alerts = NwsAlertsDecoder.decode(body, juneau) as WeatherAlerts.Active
        assertThat(alerts.alerts.map { it.id }).containsExactly("w2")
    }

    @Test
    fun malformedBodiesThrowRatherThanReadAsClear() {
        assertThrows(Exception::class.java) { NwsAlertsDecoder.decode("not json", juneau) }
        assertThrows(Exception::class.java) { NwsAlertsDecoder.decode("""{"type":"FeatureCollection"}""", juneau) }
        assertThrows(Exception::class.java) { NwsAlertsDecoder.decode("""{"features":[{}]}""", juneau) }
        assertThrows(Exception::class.java) {
            NwsAlertsDecoder.decode("""{"features":[{"properties":null}]}""", juneau)
        }
    }

    @Test
    fun aWarningBrokenInPartFailsTheCheckInsteadOfBeingDropped() {
        val noIdentity = """{"features":[{"properties":{"id":"","status":"Actual","event":"Tornado Warning"}}]}"""
        val noTitle = """{"features":[{"properties":{"id":"x","status":"Actual","event":"  ","headline":null}}]}"""
        val noStatus = """{"features":[{"properties":{"event":"Blizzard Warning"}}]}"""

        for (body in listOf(noIdentity, noTitle, noStatus)) {
            assertThrows(IllegalArgumentException::class.java) { NwsAlertsDecoder.decode(body, juneau) }
        }
    }

    @Test
    fun serverTextLosesControlCharactersAndLineBreaksAndIsCappedOnWholeCodePoints() {
        assertThat(NwsAlertsDecoder.cleanText("WINTER STORM\nWARNING\u0007\u202E  NOW\t"))
            .isEqualTo("WINTER STORM WARNING NOW")
        assertThat(NwsAlertsDecoder.cleanText(" \n\u0000 ")).isNull()

        val long = "\uD83C\uDF29".repeat(200)
        val capped = NwsAlertsDecoder.cleanText(long)!!
        assertThat(capped.codePointCount(0, capped.length)).isEqualTo(120)
        assertThat(capped).endsWith("\uD83C\uDF29…")
    }

    @Test
    fun coverageHoldsUsPlacesOnBothSidesOfTheAntimeridianAndNothingInEurope() {
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(39.7456, -97.0892))).isTrue()
        assertThat(NwsAlertCoverage.mayCover(juneau)).isTrue()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(52.9, 173.2))).isTrue() // Attu Island
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(51.88, -176.66))).isTrue() // Adak
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(19.82, -155.47))).isTrue() // Mauna Kea
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(18.22, -66.59))).isTrue() // Puerto Rico
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(18.36, -64.7))).isTrue() // St. John, USVI
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(13.44, 144.79))).isTrue() // Guam
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(15.18, 145.75))).isTrue() // Saipan
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(-14.27, -170.70))).isTrue() // American Samoa

        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(47.674, 13.019))).isFalse()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(-33.9, 18.4))).isFalse()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(35.36, 138.73))).isFalse()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(-13.83, -171.76))).isFalse() // Apia, Samoa
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(18.43, -64.62))).isFalse() // Tortola, BVI
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(64.73, 177.5))).isFalse() // Anadyr, Russia
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(66.16, -169.8))).isFalse() // Uelen, Russia
    }

    @Test
    fun usPlacesAtTheBorderAndOnLakesAndCoastsAreCovered() {
        listOf(
            48.38 to -124.72, // Cape Flattery
            48.98 to -123.07, // Point Roberts
            49.35 to -95.1, // Northwest Angle
            48.18 to -88.45, // Isle Royale
            46.49 to -84.35, // Sault Ste. Marie, Michigan
            46.12 to -83.65, // Waters north of Drummond Island
            47.5 to -87.5, // Lake Superior, U.S. waters
            42.0 to -81.5, // Lake Erie, U.S. waters
            41.71 to -82.82, // North Bass Island
            43.09 to -79.06, // Niagara Falls, New York
            44.34 to -75.92, // Alexandria Bay
            45.29 to -71.09, // Northern New Hampshire
            47.45 to -69.22, // Estcourt Station, Maine
            24.63 to -82.87, // Dry Tortugas
            25.9 to -97.5, // Brownsville
            29.18 to -102.95, // Rio Grande Village, Big Bend
            31.76 to -106.49, // El Paso
            31.34 to -108.53, // Antelope Wells
            31.5 to -108.27, // The New Mexico Bootheel's eastern edge
            32.55 to -117.04, // San Ysidro
            65.75 to -168.95, // Little Diomede
            63.78 to -171.74, // Gambell, St. Lawrence Island
            59.46 to -135.31, // Skagway
            55.91 to -130.02, // Hyder
            70.13 to -143.62 // Kaktovik
        ).forEach { (latitude, longitude) ->
            assertWithMessage("$latitude, $longitude")
                .that(NwsAlertCoverage.mayCover(GeoCoordinate(latitude, longitude))).isTrue()
        }
    }

    @Test
    fun placesAcrossTheLandBordersAreNeverSent() {
        listOf(
            48.43 to -123.37, // Victoria
            49.28 to -123.12, // Vancouver
            48.38 to -89.25, // Thunder Bay
            43.65 to -79.38, // Toronto
            44.23 to -76.48, // Kingston, Ontario
            45.5 to -73.57, // Montreal
            46.81 to -71.21, // Quebec City
            44.7 to -66.8, // Grand Manan
            26.69 to -78.98, // West End, Grand Bahama
            25.73 to -79.28, // Bimini
            23.14 to -82.36, // Havana
            25.67 to -100.31, // Monterrey
            28.63 to -106.07, // Chihuahua
            29.07 to -110.96, // Hermosillo
            31.87 to -116.6, // Ensenada
            60.72 to -135.05, // Whitehorse
            59.58 to -133.69, // Atlin
            54.31 to -130.32, // Prince Rupert
            65.78 to -169.06 // Big Diomede
        ).forEach { (latitude, longitude) ->
            assertWithMessage("$latitude, $longitude")
                .that(NwsAlertCoverage.mayCover(GeoCoordinate(latitude, longitude))).isFalse()
        }
    }

    private fun sampleBody(): String = """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "id": "https://api.weather.gov/alerts/urn:oid:2.49.0.1.840.0.storm.002.1",
              "properties": {
                "id": "urn:oid:2.49.0.1.840.0.storm.002.1",
                "areaDesc": "Haines Borough and Klukwan",
                "sent": "2026-12-16T15:44:00-09:00",
                "expires": "2026-12-16T23:45:00-09:00",
                "ends": "2026-12-18T09:00:00-09:00",
                "status": "Actual",
                "messageType": "Update",
                "severity": "Severe",
                "event": "Winter Storm Warning",
                "senderName": "NWS Juneau AK",
                "headline": "Winter Storm Warning issued December 16 by NWS Juneau AK",
                "references": [
                  {"@id": "https://api.weather.gov/alerts/urn:oid:2.49.0.1.840.0.storm.001.1",
                   "identifier": "urn:oid:2.49.0.1.840.0.storm.001.1",
                   "sender": "w-nws.webmaster@noaa.gov", "sent": "2026-12-16T03:00:00-09:00"}
                ]
              }
            },
            {
              "properties": {
                "id": "urn:oid:2.49.0.1.840.0.sps.001.1",
                "expires": "2026-12-17T12:00:00-09:00",
                "ends": null,
                "status": "Actual",
                "messageType": "Alert",
                "severity": "Unknown",
                "event": "Special Weather Statement",
                "senderName": null,
                "references": []
              }
            },
            {"properties": {"id": "urn:oid:test", "status": "Test", "messageType": "Alert", "event": "Test"}},
            {"properties": {"id": "urn:oid:cancel", "status": "Actual", "messageType": "Cancel", "event": "Flood"}},
            {"properties": {"status": "Exercise", "messageType": "Alert"}}
          ]
        }
    """.trimIndent()
}
