package app.openhikes.wear.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The home screen's row for the watch's own hike, on a small (192 dp) round watch at the largest
 * font size, in every language the app ships: its words wrap whole, never split across lines
 * ("Enregistrem / ent"), and nothing is cut off.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class WatchHomeRecordRowWordsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var shown by mutableStateOf(Shown(Locale.US, WatchRecordingState.Idle()))

    @Test
    fun theRowsWordsWrapWholeInEveryLanguageAtTheLargestFont() {
        composeRule.setContent {
            val current = shown
            key(current.locale) {
                val localized = configured(current.locale)
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalContext provides localized,
                    LocalResources provides localized.resources,
                    LocalConfiguration provides localized.resources.configuration,
                    LocalDensity provides Density(density.density, LARGEST_FONT_SCALE)
                ) {
                    OpenHikesWatchTheme(useDynamicColor = false) {
                        AppScaffold {
                            WatchHomeScreen(
                                watch = current.watch,
                                waitingCount = 0,
                                phone = WatchPhoneRecordingDisplay.NotRecording,
                                trails = emptyList(),
                                following = null,
                                onOpenRecord = {},
                                onOpenPhone = {},
                                onOpenFollow = {},
                                onOpenTrail = {}
                            )
                        }
                    }
                }
            }
        }

        val misfits = SHIPPED_LOCALES.flatMap { tag ->
            WATCH_STATES.flatMap { watch ->
                shown = Shown(Locale.forLanguageTag(tag), watch)
                composeRule.waitForIdle()
                rowTexts().mapNotNull { (text, layout) ->
                    when {
                        layout.hasVisualOverflow -> "“$text” is cut off in $tag"
                        splitsAWord(text, layout) -> "“$text” splits a word in $tag"
                        else -> null
                    }
                }
            }
        }

        assertThat(misfits).isEmpty()
    }

    private fun rowTexts(): List<Pair<String, TextLayoutResult>> = composeRule
        .onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and
                hasAnyAncestor(hasTestTag(WatchTestTags.RECORD_HIKE)),
            useUnmergedTree = true
        )
        .fetchSemanticsNodes()
        .map { node ->
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            node.config[SemanticsProperties.Text].joinToString() to layouts.single()
        }

    /** Whether a line ends between two letters of one word. */
    private fun splitsAWord(text: String, layout: TextLayoutResult): Boolean {
        val laidOut = layout.layoutInput.text.text
        return (0 until layout.lineCount - 1).any { line ->
            val end = layout.getLineEnd(line)
            end in 1 until laidOut.length && laidOut[end - 1].isLetter() && laidOut[end].isLetter()
        } &&
            text.isNotEmpty()
    }

    private fun configured(locale: Locale): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(locale)
            fontScale = LARGEST_FONT_SCALE
        }
        return context.createConfigurationContext(configuration)
    }

    private data class Shown(val locale: Locale, val watch: WatchRecordingState)

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** `app/src/main/res/xml/locales_config.xml`, the languages the watch's strings ship in. */
        val SHIPPED_LOCALES = listOf(
            "en-US", "de", "fr", "es", "it", "ru", "pl", "uk", "ro", "nl", "hr", "tr", "el", "hu", "cs", "pt-BR",
            "pt-PT"
        )

        val WATCH_STATES = listOf(
            WatchRecordingState.Idle(),
            WatchRecordingFixtures.active(distanceMeters = 5_230.0),
            WatchRecordingFixtures.active(distanceMeters = 5_230.0, isPaused = true),
            WatchRecordingState.Interrupted(5_230.0, DistanceUnit.METRIC, WatchRecordingFixtures.START_MILLIS),
            WatchRecordingState.Unsaved(5_230.0, DistanceUnit.METRIC)
        )
    }
}
