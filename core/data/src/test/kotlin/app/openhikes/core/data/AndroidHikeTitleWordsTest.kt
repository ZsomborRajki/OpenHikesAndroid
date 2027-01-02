package app.openhikes.core.data

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.testing.EnglishHikeTitleWords
import app.openhikes.core.testing.declaredAppLocaleTags
import com.google.common.truth.Truth.assertThat
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidHikeTitleWordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun englishResourcesSayWhatTheTestsEnglishWordsSay() {
        val words = AndroidHikeTitleWords(context)
        val madeOn = "Jun 15, 2026, 9:30 AM"
        assertThat(words.drawnTrail(madeOn)).isEqualTo(EnglishHikeTitleWords.drawnTrail(madeOn))
        assertThat(words.track(3)).isEqualTo(EnglishHikeTitleWords.track(3))
        assertThat(words.fileTrack("alps", 3)).isEqualTo(EnglishHikeTitleWords.fileTrack("alps", 3))
        assertThat(words.importedHike()).isEqualTo(EnglishHikeTitleWords.importedHike())
        assertThat(words.restoredHike()).isEqualTo(EnglishHikeTitleWords.restoredHike())
        assertThat(words.watchHike(madeOn)).isEqualTo(EnglishHikeTitleWords.watchHike(madeOn))
    }

    @Test
    fun aTitleIsWrittenInTheLanguageOfTheMomentItIsMade() {
        val german = AndroidHikeTitleWords(localized(Locale.GERMAN))
        val drawn = HikeTitle.drawn(null, 0L, german, ZoneOffset.UTC, Locale.GERMAN)
        assertThat(drawn).startsWith("Weg, ")
        assertThat(HikeTitle.imported(null, "alpen.gpx", trackNumber = 2, words = german)).isEqualTo("alpen, Track 2")

        val hungarian = AndroidHikeTitleWords(localized(Locale.forLanguageTag("hu")))
        assertThat(HikeTitle.imported(null, null, trackNumber = 2, words = hungarian)).isEqualTo("2. nyomvonal")
        assertThat(HikeTitle.imported(null, "alpok.gpx", trackNumber = 2, words = hungarian))
            .isEqualTo("alpok, 2. nyomvonal")

        // After a file name French writes the word in lower case, as the iOS app does.
        val french = AndroidHikeTitleWords(localized(Locale.FRENCH))
        assertThat(HikeTitle.imported(null, null, trackNumber = 2, words = french)).isEqualTo("Trace 2")
        assertThat(HikeTitle.imported(null, "alpes.gpx", trackNumber = 2, words = french)).isEqualTo("alpes, trace 2")
        assertThat(french.restoredHike()).isEqualTo("Randonnée restaurée")
        assertThat(HikeTitle.watchRecording(null, 0L, french, ZoneOffset.UTC, Locale.FRENCH))
            .startsWith("Randonnée avec la montre, ")
    }

    @Test
    fun aLongFileNameKeepsEveryLanguagesTrackTitleWithinTheTitleBounds() {
        val stem = "Ελληνικά🏔️".repeat(80)
        for (tag in declaredAppLocaleTags()) {
            val words = AndroidHikeTitleWords(localized(Locale.forLanguageTag(tag)))
            val title = HikeTitle.imported(null, "$stem.gpx", trackNumber = 12, words = words)
            assertThat(HikeTitle.bounded(title)).isEqualTo(title)
            assertThat(title).contains("12")
        }
    }

    private fun localized(locale: Locale): Context {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration)
    }

    @Test
    fun aPhoneLanguageWithoutATranslationDatesTheNameInEnglish() {
        val bulgarian = Locale.forLanguageTag("bg-BG")
        val words = AndroidHikeTitleWords(localized(bulgarian))
        val may = 1_778_837_400_000L // 2026-05-15 09:30 UTC

        val drawn = HikeTitle.drawn(null, may, words, ZoneOffset.UTC, bulgarian)
        assertThat(drawn).startsWith("Trail, ")
        assertThat(drawn).contains("May")
        assertThat(drawn).doesNotContainMatch("\\p{IsCyrillic}")
        assertThat(HikeTitle.watchRecording(null, may, words, ZoneOffset.UTC, bulgarian)).contains("May")
    }
}
