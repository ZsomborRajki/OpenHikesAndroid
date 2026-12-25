package app.openhikes

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.location.JunctionCueFormatter
import app.openhikes.core.location.JunctionSpeechPrompt
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionCue
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.ui.format.HikeMetricsFormatter
import app.openhikes.feature.recording.R as RecordingR
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35, 36, 37], application = Application::class)
class PhoneLanguageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun thePackagedTranslationsMatchTheDeclaredLanguages() {
        val declared = declaredLocales(File(repositoryRoot(), "app/src/main/res/xml/locales_config.xml"))
        assertThat(packagedLocaleConfig()).containsExactlyElementsIn(declared)

        // Android chooses the best available language using this list, which includes library
        // resources and excludes those from the system. English is present in default values/.
        val assets = context.assets
        val packaged = assets.javaClass.getMethod("getNonSystemLocales").invoke(assets) as Array<*>
        val packagedTags = packaged.filterIsInstance<String>().filter(String::isNotEmpty).toSet()
        // AAPT can keep a parent translation such as generic Portuguese alongside pt-BR and pt-PT.
        val allowedTags = declared + declared.map { Locale.forLanguageTag(it).language }
        assertThat(packagedTags).containsAtLeastElementsIn(declared - "en-US")
        assertThat(packagedTags - allowedTags.toSet()).isEmpty()
    }

    @Test
    fun spokenWarningsUseThePackagedTranslationForEveryDeclaredLanguage() {
        for (tag in packagedLocaleConfig()) {
            val localized = localizedContext(tag)
            val message = app.openhikes.core.location.R.string.junction_warnings_enabled_announcement
            assertWithMessage(tag).that(JunctionCueFormatter.warningsEnabledAnnouncement(localized))
                .isEqualTo(localized.getString(message))
        }
    }

    // Robolectric omits the manifest's localeConfig pointer from ApplicationInfo.
    private fun packagedLocaleConfig(): List<String> = context.resources.getXml(R.xml.locales_config).use { config ->
        buildList {
            while (config.next() != XmlPullParser.END_DOCUMENT) {
                if (config.eventType == XmlPullParser.START_TAG && config.name == "locale") {
                    add(config.getAttributeValue("http://schemas.android.com/apk/res/android", "name"))
                }
            }
        }
    }

    @Test
    fun thePhoneUsesItsFirstShippedLanguageForWordsFiguresAndSpeech() {
        val lists = mapOf(
            "fi-FI,de-AT" to "de-AT",
            "da-DK,fr-CH" to "fr-CH",
            "ar-EG,de-CH" to "de-CH",
            "zh-CN,ko-KR,it-IT" to "it-IT",
            "ar-EG,pt-BR" to "pt-BR",
            "fi-FI,en-US,de-DE" to "en-US"
        )
        for ((preferred, shipped) in lists) {
            val localized = localizedContext(preferred)
            assertWithMessage(preferred).that(localized.resources.configuration.locales[0].toLanguageTag())
                .isEqualTo(shipped)
            assertWithMessage(preferred).that(recordingText(localized))
                .isEqualTo(recordingText(localizedContext(shipped)))
        }
        val german = recordingText(localizedContext("fi-FI,de-AT"))
        assertThat(german).containsAtLeast("Aufzeichnung", "5,2 km", "1 Stunde, 2 Minuten")
    }

    @Test
    @Config(qualifiers = "de-rDE")
    fun thePhoneUsesEnglishWordsAndFiguresWhenItsContextHasNoShippedLanguage() {
        val localized = localizedContext("fi-FI,ko-KR")
        assertThat(recordingText(localized)).containsAtLeast("Recording", "5,2 km", "1 hour 2 minutes")
    }

    private fun recordingText(localized: Context): List<String> {
        val locale = localized.resources.configuration.locales[0]
        return listOf(
            localized.getString(RecordingR.string.recording_phase_recording),
            HikeMetricsFormatter.formatDistance(5_230.0, DistanceUnit.METRIC, locale),
            HikeMetricsFormatter.formatSpokenDuration(3_754.0, locale),
            JunctionCueFormatter.formatSpokenPrompt(
                localized,
                JunctionSpeechPrompt.Cue(JunctionCue(0, JunctionManeuver.KEEP_LEFT, 50.0), DistanceUnit.METRIC)
            )
        )
    }

    private fun localizedContext(tags: String): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocales(LocaleList.forLanguageTags(tags))
        }
        return context.createConfigurationContext(configuration)
    }
}
