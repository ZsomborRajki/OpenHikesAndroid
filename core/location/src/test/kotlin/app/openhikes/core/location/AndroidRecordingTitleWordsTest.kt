package app.openhikes.core.location

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.RecordingTimeOfDay
import app.openhikes.core.testing.EnglishRecordingTitleWords
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AndroidRecordingTitleWordsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun englishResourcesSayWhatTheTestsEnglishWordsSay() {
        val words = AndroidRecordingTitleWords(context)
        for (timeOfDay in RecordingTimeOfDay.entries) {
            assertThat(words.timeOfDay(timeOfDay, "Jun 15, 2026"))
                .isEqualTo(EnglishRecordingTitleWords.timeOfDay(timeOfDay, "Jun 15, 2026"))
        }
        assertThat(words.loop("Ridge Trail")).isEqualTo(EnglishRecordingTitleWords.loop("Ridge Trail"))
        assertThat(words.placeAndDay("Bad Reichenhall", "Jun 15, 2026"))
            .isEqualTo(EnglishRecordingTitleWords.placeAndDay("Bad Reichenhall", "Jun 15, 2026"))
        assertThat(words.townTrailAndDay("Bad Reichenhall", "Ridge Trail", "Jun 15, 2026"))
            .isEqualTo(EnglishRecordingTitleWords.townTrailAndDay("Bad Reichenhall", "Ridge Trail", "Jun 15, 2026"))
    }

    @Test
    fun eachLanguagePutsTheLoopsWordWhereItsGrammarWantsIt() {
        val german = AndroidRecordingTitleWords(localized(Locale.GERMAN))
        assertThat(german.loop("Malerwinkel")).isEqualTo("Rundweg Malerwinkel")
        assertThat(german.timeOfDay(RecordingTimeOfDay.MORNING, "15.06.2026"))
            .isEqualTo("Morgenwanderung – 15.06.2026")

        val hungarian = AndroidRecordingTitleWords(localized(Locale.forLanguageTag("hu")))
        assertThat(hungarian.loop("Rám-szakadék")).isEqualTo("Rám-szakadék körtúra")
    }

    private fun localized(locale: Locale): Context {
        val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
        return context.createConfigurationContext(configuration)
    }
}
