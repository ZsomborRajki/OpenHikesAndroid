package app.openhikes.wear

import android.app.Application
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.wear.tile.PhoneRecordingTileContent
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * The languages the watch app is packaged with, and what a watch set to several languages reads.
 *
 * Android takes a language from the watch's list by the resources the APK carries, the libraries'
 * as well as the app's. With Korean library resources in the APK, a watch set to Korean, then
 * German, would read the app's words in English. So the APK carries the languages `locales_config.xml`
 * ships and no others (`androidResources.localeFilters` in `wear/build.gradle.kts`), and that watch
 * reads the app in German throughout: its words, its drawn figures and its spoken ones.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class WatchLanguageTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theAppCarriesTheShippedLanguagesAndNoOthers() {
        val declared = declaredLocales()
        val translations = declared.filterNot { it.language == ENGLISH }
        val packaged = context.assets.packagedLocales().map(Locale::forLanguageTag)

        assertThat(packaged.map { it.language }.toSet())
            .containsExactlyElementsIn(translations.map { it.language }.toSet())
        assertThat(packaged).containsAtLeastElementsIn(translations)
    }

    /**
     * A watch whose first language the app does not ship reads it in its next one that the app
     * does, its words and figures alike, as a watch set to that language alone does; one with no
     * shipped language reads it in English, words and figures alike.
     */
    @Test
    fun aWatchReadsTheAppInItsFirstShippedLanguageThroughout() {
        val lists = mapOf(
            listOf("ja-JP", "de-DE") to "ja-JP",
            listOf("ko-KR", "de-DE") to "de-DE",
            listOf("fi-FI", "fr-CH") to "fr-CH",
            listOf("fi-FI", "sv-FI", "fr-CH") to "sv-FI",
            listOf("zh-CN", "ko-KR", "it-IT") to "it-IT",
            listOf("ar-EG", "pt-BR") to "pt-BR",
            listOf("ko-KR") to "en-KR"
        )
        for ((list, shipped) in lists) {
            val listed = tile(resources(*list.toTypedArray()))
            val alone = tile(resources(shipped))

            assertWithMessage("$list").that(listed.title).isEqualTo(alone.title)
            assertWithMessage("$list").that(listed.headline).isEqualTo(alone.headline)
            assertWithMessage("$list").that(listed.detail).isEqualTo(alone.detail)
            assertWithMessage("$list").that(listed.spoken).isEqualTo(alone.spoken)
            assertWithMessage("$list").that(listed.primaryDescription).isEqualTo(alone.primaryDescription)
        }
        assertThat(tile(resources("ko-KR", "de-DE")).spoken)
            .isEqualTo("Aufzeichnung auf deinem Telefon, 1 Stunde, 2 Minuten, 5,2 Kilometer, Thumsee Loop")
        assertThat(tile(resources("ja-JP", "de-DE")).spoken)
            .isEqualTo("スマートフォンで記録中, 1 時間2 分, 5.2 キロメートル, Thumsee Loop")

        val swedish = tile(resources("sv-SE", "en-US"))
        assertThat(swedish.headline).isEqualTo("1\u00A0tim 02\u00A0min")
        assertThat(swedish.detail).isEqualTo("5,2\u00A0km")
        assertThat(swedish.spoken)
            .isEqualTo("Spelar in på telefonen, 1 timme 2 minuter, 5,2 kilometer, Thumsee Loop")
    }

    private fun tile(resources: Resources): PhoneRecordingTileContent = PhoneRecordingTileContent.from(
        resources,
        WatchPhoneLinkState().received(
            WatchPhoneRecording(
                state = WatchPhoneRecordingState.RECORDING,
                elapsedSeconds = 3_754.0,
                distanceMeters = 5_230.0,
                distanceUnit = DistanceUnit.METRIC,
                trailName = "Thumsee Loop",
                updatedAtEpochMillis = 1L
            ),
            atMonotonicMillis = 0L
        ),
        nowMonotonicMillis = 0L
    )

    private fun resources(vararg tags: String): Resources {
        val locales = LocaleList(*tags.map(Locale::forLanguageTag).toTypedArray())
        val configuration = Configuration(context.resources.configuration).apply { setLocales(locales) }
        return context.createConfigurationContext(configuration).resources
    }

    /**
     * The locales of the app's own resources, the libraries' included and the system's left out: the
     * list Android chooses a language by (`AssetManager.getNonSystemLocales`, hidden).
     */
    @Suppress("UNCHECKED_CAST")
    private fun AssetManager.packagedLocales(): List<String> =
        (javaClass.getMethod("getNonSystemLocales").invoke(this) as Array<String>).toList()

    /** The locales `app/src/main/res/xml/locales_config.xml` ships. */
    private fun declaredLocales(): List<Locale> {
        val root = generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile && File(it, "app").isDirectory }
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(root, "app/src/main/res/xml/locales_config.xml"))
        val nodes = config.getElementsByTagName("locale")
        return (0 until nodes.length)
            .map { Locale.forLanguageTag((nodes.item(it) as Element).getAttribute("android:name")) }
    }

    private companion object {
        const val ENGLISH = "en"
    }
}
