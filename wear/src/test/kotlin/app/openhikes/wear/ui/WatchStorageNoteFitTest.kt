package app.openhikes.wear.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.icu.text.BreakIterator
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingFixtures
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlin.math.hypot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the Record screen says when the storage is full, on a small (192 dp) round watch at the
 * largest font size, in every language the app ships: scrolled to the middle, all of it is inside
 * the round screen at once, with no word split across lines and nothing cut off. The title that says
 * it of a paused hike is seen without a scroll, and moves no button.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class WatchStorageNoteFitTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var shown by mutableStateOf(Shown(Locale.US, isPaused = false))

    @Test
    fun theNoteFitsTheRoundScreenInEveryLanguageAtTheLargestFont() {
        showScreen()

        val misfits = declaredAppLocaleTags().flatMap { tag ->
            listOf(false, true).mapNotNull { isPaused ->
                shown = Shown(Locale.forLanguageTag(tag), isPaused)
                composeRule.waitForIdle()
                val layout = noteLayout()
                val problem = when {
                    layout.hasVisualOverflow -> "is cut off"
                    splitsAWord(layout, shown.locale) -> "splits a word"
                    !fitsTheRoundScreen(layout) -> "runs under the bezel"
                    else -> null
                }
                problem?.let { "“${layout.layoutInput.text}” $it in $tag" }
            }
        }

        assertThat(misfits).isEmpty()
    }

    @Test
    fun theTitleOfAPausedHikeSaysItInViewAndLeavesTheButtonsWhereTheyWere() {
        showScreen()

        val misfits = declaredAppLocaleTags().flatMap { tag ->
            FONT_SCALES.mapNotNull { fontScale ->
                val paused = Shown(Locale.forLanguageTag(tag), isPaused = true, fontScale, storageFull = false)
                shown = paused
                composeRule.waitForIdle()
                val buttons = stopButton()
                shown = paused.copy(storageFull = true)
                composeRule.waitForIdle()
                val title = configured(shown).getString(R.string.record_paused_storage_title)
                val layout = layoutOf(composeRule.onNodeWithText(title).assertIsDisplayed())
                val problem = when {
                    layout.hasVisualOverflow -> "is cut off"
                    splitsAWord(layout, shown.locale) -> "splits a word"
                    stopButton() != buttons -> "moves the buttons"
                    else -> null
                }
                problem?.let { "“$title” $it in $tag at $fontScale" }
            }
        }

        assertThat(misfits).isEmpty()
    }

    private fun showScreen() {
        composeRule.setContent {
            val current = shown
            key(current) {
                val localized = configured(current)
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalContext provides localized,
                    LocalResources provides localized.resources,
                    LocalConfiguration provides localized.resources.configuration,
                    LocalDensity provides Density(density.density, current.fontScale)
                ) {
                    OpenHikesWatchTheme(useDynamicColor = false) {
                        AppScaffold {
                            WatchRecordingScreen(
                                state = WatchRecordingFixtures.active(isPaused = current.isPaused)
                                    .copy(storageFull = current.storageFull),
                                waiting = WaitingWalks(isLoaded = true),
                                needsPermission = false,
                                actions = WatchRecordingActions(),
                                nowEpochMillis = { WatchRecordingFixtures.START_MILLIS }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun noteLayout(): TextLayoutResult {
        composeRule.onNode(hasScrollToNodeAction())
            .performScrollToNode(hasTestTag(WatchTestTags.RECORD_STORAGE_NOTE))
        return layoutOf(composeRule.onNodeWithTag(WatchTestTags.RECORD_STORAGE_NOTE))
    }

    private fun stopButton(): Rect =
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    private fun layoutOf(text: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        text.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    /** Whether every line is inside the round screen while the note stands in its middle. */
    private fun fitsTheRoundScreen(layout: TextLayoutResult): Boolean {
        val radius = context.resources.displayMetrics.run { minOf(widthPixels, heightPixels) } / 2f
        val middleX = layout.size.width / 2f
        val middleY = layout.size.height / 2f
        return (0 until layout.lineCount).all { line ->
            val reachX = maxOf(middleX - layout.getLineLeft(line), layout.getLineRight(line) - middleX)
            val reachY = maxOf(middleY - layout.getLineTop(line), layout.getLineBottom(line) - middleY)
            hypot(reachX, reachY) <= radius
        }
    }

    /** Whether a line ends where the language disallows a break. */
    private fun splitsAWord(layout: TextLayoutResult, locale: Locale): Boolean {
        val boundaries = BreakIterator.getLineInstance(locale).apply { setText(layout.layoutInput.text.text) }
        return (0 until layout.lineCount - 1).any { line -> !boundaries.isBoundary(layout.getLineEnd(line)) }
    }

    private fun configured(shown: Shown): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(shown.locale)
            fontScale = shown.fontScale
        }
        return context.createConfigurationContext(configuration)
    }

    private data class Shown(
        val locale: Locale,
        val isPaused: Boolean,
        val fontScale: Float = LARGEST_FONT_SCALE,
        val storageFull: Boolean = true
    )

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** All of Wear OS's font sizes. */
        val FONT_SCALES = listOf(0.94f, 1f, 1.06f, 1.12f, 1.18f, LARGEST_FONT_SCALE)
    }
}
