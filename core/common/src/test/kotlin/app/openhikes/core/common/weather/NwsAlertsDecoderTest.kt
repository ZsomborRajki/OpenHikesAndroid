package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlerts
import com.google.common.truth.Truth.assertThat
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
    fun leavesOutTestsCancellationsAndAlertsWithoutAnIdentityOrTitle() {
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
    fun malformedBodiesThrowRatherThanReadAsClear() {
        assertThrows(Exception::class.java) { NwsAlertsDecoder.decode("not json", juneau) }
    }

    @Test
    fun coverageBoxesHoldUsPlacesOnBothSidesOfTheAntimeridianAndNothingInEurope() {
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(39.7456, -97.0892))).isTrue()
        assertThat(NwsAlertCoverage.mayCover(juneau)).isTrue()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(52.9, 173.2))).isTrue() // Attu Island
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(19.82, -155.47))).isTrue() // Mauna Kea
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(18.22, -66.59))).isTrue() // Puerto Rico
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(13.44, 144.79))).isTrue() // Guam
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(-14.27, -170.70))).isTrue() // American Samoa

        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(47.674, 13.019))).isFalse()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(-33.9, 18.4))).isFalse()
        assertThat(NwsAlertCoverage.mayCover(GeoCoordinate(35.36, 138.73))).isFalse()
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
            {"properties": {"id": "", "status": "Actual", "messageType": "Alert", "event": "No identity"}},
            {"properties": {"id": "urn:oid:untitled", "status": "Actual", "messageType": "Alert"}}
          ]
        }
    """.trimIndent()
}
