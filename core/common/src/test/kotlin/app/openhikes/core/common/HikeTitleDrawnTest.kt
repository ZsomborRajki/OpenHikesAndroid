package app.openhikes.core.common

import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class HikeTitleDrawnTest {
    @Test
    fun drawnPrefersBoundedCustomName() {
        val title = HikeTitle.drawn(
            name = "  Saturday Ridge  ",
            madeOnEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )
        assertThat(title).isEqualTo("Saturday Ridge")
    }

    @Test
    fun drawnFallsBackToTimestampedTrailNameWhenBlank() {
        val title = HikeTitle.drawn(
            name = "   ",
            madeOnEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )
        assertThat(title).startsWith("Trail, ")
        assertThat(title).contains("2025")
    }

    @Test
    fun drawnRespectsGraphemeAndByteLimits() {
        val longEmoji = "🥾".repeat(150)
        val title = HikeTitle.drawn(
            name = longEmoji,
            madeOnEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )
        assertThat(title.encodeToByteArray().size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
        assertThat(title).isEqualTo("🥾".repeat(128))
    }

    @Test
    fun aPhoneLanguageWithoutATranslationDatesTheNameInEnglish() {
        val title = HikeTitle.drawn(
            name = null,
            madeOnEpochMillis = 1_767_225_600_000L, // 2026-01-01 00:00 UTC
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.forLanguageTag("fi-FI")
        )
        assertThat(title).contains("Jan")
        assertThat(title).doesNotContain("tammi")
    }
}
