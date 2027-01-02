package app.openhikes.core.common.places

import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Test

class CommonsDateTest {
    @Test
    fun aDateAloneKeepsItsDayInEveryZone() {
        for (zone in ZONES) {
            for (raw in listOf(
                "2019-01-01",
                "2019:01:01",
                """<time class="dtstart" datetime="2019-01-01">1 January 2019</time>"""
            )) {
                assertThat(shown(raw, zone)?.toLocalDate()).isEqualTo(LocalDate.of(2019, 1, 1))
            }
        }
    }

    @Test
    fun aCameraTimeWithoutAZoneIsShownAsTheCameraWroteIt() {
        for (zone in ZONES) {
            for (raw in listOf("2019-06-01 18:30:05", "2019:06:01 18:30:05", "2019-06-01T18:30:05")) {
                assertThat(shown(raw, zone)).isEqualTo(LocalDateTime.of(2019, 6, 1, 18, 30, 5))
            }
            assertThat(shown("2019-06-01 23:59", zone)).isEqualTo(LocalDateTime.of(2019, 6, 1, 23, 59))
        }
    }

    @Test
    fun aDateAloneKeepsItsDayWhereMidnightWasSkipped() {
        assertThat(shown("2018-11-04", ZoneId.of("America/Sao_Paulo"))?.toLocalDate())
            .isEqualTo(LocalDate.of(2018, 11, 4))
    }

    @Test
    fun aTimeWithItsOwnZoneIsTheSameInstantInEveryZone() {
        for (zone in ZONES) {
            assertThat(CommonsDate.parseOriginal("2019-06-01T18:30:00Z", zone))
                .isEqualTo(Instant.parse("2019-06-01T18:30:00Z").toEpochMilli())
            assertThat(CommonsDate.parseOriginal("2019-06-01T18:30:00+02:00", zone))
                .isEqualTo(Instant.parse("2019-06-01T16:30:00Z").toEpochMilli())
        }
    }

    @Test
    fun aReadingWithNoWholeDateFallsBackToTheUploadTime() {
        val uploaded = "2024-01-02T03:04:05Z"
        for (zone in ZONES) {
            for (raw in listOf(null, "", "2019", "2019-06", "2019-02-30", "between 1900 and 1910", "1700-01-01")) {
                assertThat(CommonsDate.parseOriginal(raw, zone)).isNull()
                assertThat(CommonsDate.parseEpochMillis(raw, uploaded, zone))
                    .isEqualTo(Instant.parse(uploaded).toEpochMilli())
            }
        }
        assertThat(CommonsDate.parseEpochMillis("not a date", null, ZONES.first())).isEqualTo(0L)
    }

    @Test
    fun onlyATimeThatNamesNoZoneIsKeptAsWritten() {
        assertThat(CommonsDate.parseWithoutZone("2019:06:01 18:30:05"))
            .isEqualTo(LocalDateTime.of(2019, 6, 1, 18, 30, 5))
        assertThat(CommonsDate.parseWithoutZone("2019-01-01")).isEqualTo(LocalDateTime.of(2019, 1, 1, 0, 0))
        for (raw in listOf(
            null,
            "2019",
            "2019-06-01T18:30:00Z",
            """<time datetime="2019-06-01T18:30:00+02:00">2019-06-01 18:30</time>"""
        )) {
            assertThat(CommonsDate.parseWithoutZone(raw)).isNull()
        }
    }

    private fun shown(raw: String, zone: ZoneId): LocalDateTime? = CommonsDate.parseOriginal(raw, zone)
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() }

    private companion object {
        val ZONES = listOf(
            "Pacific/Honolulu",
            "America/Denver",
            "UTC",
            "Europe/Budapest",
            "Asia/Tokyo",
            "Pacific/Auckland",
            "Pacific/Kiritimati"
        ).map(ZoneId::of)
    }
}
