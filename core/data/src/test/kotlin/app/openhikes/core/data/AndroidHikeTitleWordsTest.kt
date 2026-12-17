package app.openhikes.core.data

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.HikeTitle
import app.openhikes.core.testing.EnglishHikeTitleWords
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
        assertThat(words.importedHike()).isEqualTo(EnglishHikeTitleWords.importedHike())
    }

    @Test
    fun aTitleIsWrittenInTheLanguageOfTheMomentItIsMade() {
        val german = AndroidHikeTitleWords(localized(Locale.GERMAN))
        val drawn = HikeTitle.drawn(null, 0L, german, ZoneOffset.UTC, Locale.GERMAN)
        assertThat(drawn).startsWith("Weg, ")
        assertThat(HikeTitle.imported(null, "alpen.gpx", trackNumber = 2, words = german)).isEqualTo("alpen, Track 2")

        val hungarian = AndroidHikeTitleWords(localized(Locale.forLanguageTag("hu")))
        assertThat(HikeTitle.imported(null, null, trackNumber = 2, words = hungarian)).isEqualTo("2. nyomvonal")
    }

    private fun localized(locale: Locale): Context {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration)
    }
}
