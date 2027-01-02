package app.openhikes.core.common

import app.openhikes.core.testing.EnglishRecordingTitleWords
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class RecordingTitleTest {
    @Test
    fun formatsTimeOfDayAndLocalizedDateWithinTitleBounds() {
        val morningMillis = Instant.parse("2026-11-20T08:30:00Z").toEpochMilli()
        val afternoonMillis = Instant.parse("2026-11-20T14:15:00Z").toEpochMilli()
        val eveningMillis = Instant.parse("2026-11-20T19:45:00Z").toEpochMilli()
        val nightMillis = Instant.parse("2026-11-20T02:10:00Z").toEpochMilli()

        assertThat(RecordingTitle.defaultTitle(morningMillis, EnglishRecordingTitleWords, ZoneOffset.UTC, Locale.US))
            .isEqualTo("Morning Hike – Nov 20, 2026")
        assertThat(RecordingTitle.defaultTitle(afternoonMillis, EnglishRecordingTitleWords, ZoneOffset.UTC, Locale.US))
            .isEqualTo("Afternoon Hike – Nov 20, 2026")
        assertThat(RecordingTitle.defaultTitle(eveningMillis, EnglishRecordingTitleWords, ZoneOffset.UTC, Locale.US))
            .isEqualTo("Evening Hike – Nov 20, 2026")
        assertThat(RecordingTitle.defaultTitle(nightMillis, EnglishRecordingTitleWords, ZoneOffset.UTC, Locale.US))
            .isEqualTo("Hike – Nov 20, 2026")
    }

    @Test
    fun recordingStopNameDistinguishesUnchangedOfferedTitleFromCustomInput() {
        val offered = "Afternoon Hike – Nov 20, 2026"
        assertThat(RecordingStopName.typed(offered, offered)).isNull()
        assertThat(RecordingStopName.typed("   ", offered)).isEqualTo(null)
        assertThat(RecordingStopName.typed("Summit Day", offered)).isEqualTo("Summit Day")

        val tooLong = "🥾".repeat(140)
        val result = RecordingStopName.typed(tooLong, offered)
        assertThat(result).isNotNull()
        assertThat(result!!.toByteArray(Charsets.UTF_8).size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
    }

    @Test
    fun aPhoneLanguageWithoutATranslationDatesTheNameInEnglish() {
        val startedAt = Instant.parse("2026-05-15T08:30:00Z").toEpochMilli()
        val danish = Locale.forLanguageTag("da-DK")

        assertThat(RecordingTitle.defaultTitle(startedAt, EnglishRecordingTitleWords, ZoneOffset.UTC, danish))
            .isEqualTo("Morning Hike – 15 May 2026")
        assertThat(
            RecordingTitle.title(
                city = "Ribe",
                trail = null,
                shape = null,
                startedAtEpochMillis = startedAt,
                words = EnglishRecordingTitleWords,
                zoneId = ZoneOffset.UTC,
                locale = danish
            )
        ).isEqualTo("Ribe – 15 May 2026")
    }
}
