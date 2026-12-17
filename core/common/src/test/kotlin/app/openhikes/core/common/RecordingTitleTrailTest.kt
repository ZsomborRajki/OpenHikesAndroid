package app.openhikes.core.common

import app.openhikes.core.model.RouteShape
import app.openhikes.core.testing.EnglishRecordingTitleWords
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test

class RecordingTitleTrailTest {
    private val sampleDateMillis = 1_781_510_400_000L // June 15, 2026

    @Test
    fun composesTrailCityLoopAndDateWithoutDuplicateTownOrLoop() {
        val namedLoop = RecordingTitle.title(
            city = "Bad Reichenhall",
            trail = "Thumsee Ridge Path",
            shape = RouteShape.LOOP,
            startedAtEpochMillis = sampleDateMillis,
            words = EnglishRecordingTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )
        val expectedDay = RecordingTitle.day(sampleDateMillis, zoneId = ZoneOffset.UTC, locale = Locale.US)
        assertThat(namedLoop).isEqualTo("Bad Reichenhall – Thumsee Ridge Path Loop – $expectedDay")

        val cityAlreadyInTrail = RecordingTitle.title(
            city = "Thumsee",
            trail = "Thumsee Rundweg",
            shape = RouteShape.LOOP,
            startedAtEpochMillis = sampleDateMillis,
            words = EnglishRecordingTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )
        assertThat(cityAlreadyInTrail).isEqualTo("Thumsee Rundweg – $expectedDay")
    }

    @Test
    fun detectsLoopWordingAcrossSupportedLanguages() {
        assertThat(RecordingTitle.saysLoop("Thumsee Loop")).isTrue()
        assertThat(RecordingTitle.saysLoop("Thumsee Rundweg")).isTrue()
        assertThat(RecordingTitle.saysLoop("Boucle du Lac")).isTrue()
        assertThat(RecordingTitle.saysLoop("Ridge Trail")).isFalse()
    }

    @Test
    fun truncatesLongTrailNameOnGraphemeClusterBoundaryPreservingLoopAndDay() {
        val longTrail = "🥾".repeat(160)
        val title = RecordingTitle.title(
            city = null,
            trail = longTrail,
            shape = RouteShape.LOOP,
            startedAtEpochMillis = sampleDateMillis,
            words = EnglishRecordingTitleWords,
            zoneId = ZoneOffset.UTC,
            locale = Locale.US
        )

        val expectedDay = RecordingTitle.day(sampleDateMillis, zoneId = ZoneOffset.UTC, locale = Locale.US)
        assertThat(title).isNotNull()
        assertThat(title!!).endsWith(" Loop – $expectedDay")
        assertThat(title.toByteArray(Charsets.UTF_8).size).isAtMost(HikeTitle.MAXIMUM_UTF8_BYTES)
        assertThat(HikeTitle.bounded(title)).isEqualTo(title)
        assertThat(title.any { it.isSurrogate() && !Character.isValidCodePoint(it.code) }).isFalse()
    }
}
