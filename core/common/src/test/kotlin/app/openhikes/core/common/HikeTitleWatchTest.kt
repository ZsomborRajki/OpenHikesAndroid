package app.openhikes.core.common

import app.openhikes.core.testing.EnglishHikeTitleWords
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class HikeTitleWatchTest {
    @Test
    fun aWalkAlongATrailIsNamedAfterIt() {
        val title = HikeTitle.watchRecording(
            trailName = "  Ridge Loop ",
            recordedAtEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )

        assertThat(title).isEqualTo("Ridge Loop")
    }

    @Test
    fun aWalkAlongNoTrailIsAWatchHikeWithItsStart() {
        val title = HikeTitle.watchRecording(
            trailName = null,
            recordedAtEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )

        assertThat(title).startsWith("Watch Hike, ")
        assertThat(title).contains("2025")
    }

    @Test
    fun aBlankTrailNameCountsAsNone() {
        val title = HikeTitle.watchRecording(
            trailName = "   ",
            recordedAtEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )

        assertThat(title).startsWith("Watch Hike, ")
    }

    @Test
    fun aLongTrailNameIsCutOnWholeGraphemes() {
        val title = HikeTitle.watchRecording(
            trailName = "👨‍👩‍👧".repeat(200),
            recordedAtEpochMillis = 1_760_000_000_000L,
            words = EnglishHikeTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )

        assertThat(title.encodeToByteArray().size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
        assertThat(title.length % "👨‍👩‍👧".length).isEqualTo(0)
    }
}
