package app.openhikes.core.common.weather

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.OpenedWeatherWarning
import app.openhikes.core.model.PostedWeatherWarning
import app.openhikes.core.model.WeatherAlertOrigin
import app.openhikes.core.model.WeatherAlertSeverity
import app.openhikes.core.model.WeatherAlertSummary
import app.openhikes.core.model.WeatherIssueGrade
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WeatherWarningCodecTest {
    private val warning = OpenedWeatherWarning(
        alert = WeatherAlertSummary(
            id = "urn:oid:2.49.0.1.840.0.storm",
            summary = "Severe Thunderstorm Warning",
            severity = WeatherAlertSeverity.EXTREME,
            detailsUrl = "https://forecast.weather.gov/MapClick.php?lat=40.0000&lon=-105.2800",
            source = "NWS Denver CO",
            endsAtEpochMillis = 1_750_003_600_000L,
            languageTag = "en-US"
        ),
        origin = WeatherAlertOrigin(GeoCoordinate(40.0, -105.28), 1_750_000_000_000L),
        placeName = "Flatirons “Loop”"
    )

    @Test
    fun theWholeWarningSurvivesAndALongChainOfEarlierIssuesStaysBehind() {
        val chain = List(5_000) { "urn:oid:2.49.0.1.840.0.$it" }
        val encoded = WeatherWarningCodec.encode(warning.copy(alert = warning.alert.copy(replacesIds = chain)))

        assertThat(encoded.length).isLessThan(1_000)
        assertThat(WeatherWarningCodec.decode(encoded)).isEqualTo(warning)
    }

    @Test
    fun theWarningKeptOnDiskKeepsTheIssuesItReplaces() {
        val posted = PostedWeatherWarning(
            warning = warning.copy(alert = warning.alert.copy(replacesIds = listOf("storm-1", "storm-2"))),
            isRead = true,
            history = listOf(
                WeatherIssueGrade("storm-1", WeatherAlertSeverity.EXTREME),
                WeatherIssueGrade("storm-2", WeatherAlertSeverity.MODERATE),
                WeatherIssueGrade("storm-3", WeatherAlertSeverity.SEVERE),
                warning.grade
            ),
            survivor = warning.alert.copy(
                id = "storm-3",
                severity = WeatherAlertSeverity.SEVERE,
                endsAtEpochMillis = warning.endEpochMillis + 1,
                replacesIds = listOf("storm-1")
            ),
            parents = mapOf("storm-3" to setOf("storm-1"), warning.id to setOf("storm-1", "storm-2"))
        )

        assertThat(WeatherWarningCodec.decodePosted(WeatherWarningCodec.encodePosted(posted))).isEqualTo(posted)
    }

    @Test
    fun anOlderReadWarningWithoutHistoryStillLoads() {
        val raw = """{"warning":${WeatherWarningCodec.encode(warning)},"isRead":true}"""
        assertThat(WeatherWarningCodec.decodePosted(raw)).isEqualTo(PostedWeatherWarning(warning, isRead = true))
    }

    @Test
    fun anythingElseIsNoWarning() {
        val outOfRange = WeatherWarningCodec.encode(warning).replace("\"latitude\":40.0", "\"latitude\":400.0")
        listOf(null, "", "{}", "storm-1", outOfRange).forEach { raw ->
            assertThat(WeatherWarningCodec.decode(raw)).isNull()
        }
    }
}
