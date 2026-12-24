package app.openhikes.wear.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasParent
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
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import kotlin.math.hypot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What the Record screen says when the storage is full, or Location is off, on a small (192 dp)
 * round watch at the largest font size, in every language the app ships: scrolled to the middle, all
 * of it is inside the round screen at once, with no word split across lines and nothing cut off. The
 * title that says it of a paused hike, or that the hike paused itself, is seen without a scroll, and
 * moves no button. The climb and the average speed, each with its name, fit the same way.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class WatchRecordingNoteFitTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var shown by mutableStateOf(Shown(Locale.US, Reason.STORAGE_FULL, isPaused = false))

    @Test
    fun theNoteFitsTheRoundScreenInEveryLanguageAtTheLargestFont() {
        showScreen()

        val misfits = declaredAppLocaleTags().flatMap { tag ->
            listOf(
                Shown(Locale.forLanguageTag(tag), Reason.STORAGE_FULL, isPaused = false),
                Shown(Locale.forLanguageTag(tag), Reason.STORAGE_FULL),
                Shown(Locale.forLanguageTag(tag), Reason.LOCATION_OFF)
            ).mapNotNull { case ->
                shown = case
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
    fun theButtonThatOpensTheSettingsKeepsItsWordsWholeInEveryLanguageAtTheLargestFont() {
        showScreen()

        val misfits = declaredAppLocaleTags().mapNotNull { tag ->
            shown = Shown(Locale.forLanguageTag(tag), Reason.LOCATION_OFF)
            composeRule.waitForIdle()
            composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag(WatchTestTags.LOCATION_SETTINGS))
            val label = configured(shown).getString(R.string.location_open_settings)
            val layout = layoutOf(composeRule.onNodeWithText(label, useUnmergedTree = true))
            "“$label” in $tag".takeIf { layout.hasVisualOverflow || splitsAWord(layout, shown.locale) }
        }

        assertThat(misfits).isEmpty()
    }

    @Test
    fun theTitleOfAPausedHikeSaysItInViewAndLeavesTheButtonsWhereTheyWere() {
        showScreen()

        val misfits = declaredAppLocaleTags().flatMap { tag ->
            FONT_SCALES.flatMap { fontScale ->
                val paused = Shown(Locale.forLanguageTag(tag), Reason.NONE, fontScale = fontScale)
                shown = paused
                composeRule.waitForIdle()
                val buttons = stopButton()
                listOf(Reason.STORAGE_FULL, Reason.LOCATION_OFF, Reason.AUTO_PAUSED).mapNotNull { reason ->
                    shown = paused.copy(reason = reason)
                    composeRule.waitForIdle()
                    val title = configured(shown).getString(checkNotNull(reason.title))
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
        }

        assertThat(misfits).isEmpty()
    }

    @Test
    fun theClimbAndTheAverageSpeedFitTheRoundScreenInEveryLanguageAtTheLargestFont() {
        showScreen()

        val misfits = declaredAppLocaleTags().flatMap { tag ->
            DistanceUnit.entries.flatMap { unit ->
                shown = Shown(Locale.forLanguageTag(tag), Reason.NONE, isPaused = false, unit = unit)
                composeRule.waitForIdle()
                listOf(WatchTestTags.RECORD_CLIMB, WatchTestTags.RECORD_AVERAGE_SPEED).mapNotNull { figure ->
                    val (name, value) = figureLayouts(figure)
                    val problem = when {
                        name.hasVisualOverflow || value.hasVisualOverflow -> "is cut off"
                        splitsAWord(name, shown.locale) || value.lineCount > 1 -> "splits a word"
                        !fitsTheRoundScreen(name, value) -> "runs under the bezel"
                        else -> null
                    }
                    problem?.let { "“${name.layoutInput.text} ${value.layoutInput.text}” $it in $tag" }
                }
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
                                state = current.state,
                                distanceUnit = current.unit,
                                waiting = WaitingWalks(isLoaded = true),
                                needsPermission = false,
                                actions = WatchRecordingActions(),
                                isLocationOff = current.reason == Reason.LOCATION_OFF,
                                nowEpochMillis = { WatchRecordingFixtures.START_MILLIS }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun noteLayout(): TextLayoutResult {
        val tag = checkNotNull(shown.reason.noteTag)
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        return layoutOf(composeRule.onNodeWithTag(tag))
    }

    /** The name and the value of the figure tagged [tag], as they are drawn one above the other. */
    private fun figureLayouts(tag: String): List<TextLayoutResult> {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        val texts = composeRule.onAllNodes(hasParent(hasTestTag(tag)), useUnmergedTree = true)
        return List(texts.fetchSemanticsNodes().size) { layoutOf(texts[it]) }
    }

    private fun stopButton(): Rect =
        composeRule.onNodeWithTag(WatchTestTags.RECORD_STOP).assertIsDisplayed().fetchSemanticsNode().boundsInRoot

    /** Whether every line is inside the round screen while [stacked] stand in its middle, one under the other. */
    private fun fitsTheRoundScreen(vararg stacked: TextLayoutResult): Boolean {
        val radius = context.resources.displayMetrics.run { minOf(widthPixels, heightPixels) } / 2f
        val middleY = stacked.sumOf { it.size.height } / 2f
        var top = 0f
        return stacked.all { layout ->
            val middleX = layout.size.width / 2f
            val lineTop = top
            top += layout.size.height
            (0 until layout.lineCount).all { line ->
                val reachX = maxOf(middleX - layout.getLineLeft(line), layout.getLineRight(line) - middleX)
                val reachY = maxOf(
                    middleY - lineTop - layout.getLineTop(line),
                    lineTop + layout.getLineBottom(line) - middleY
                )
                hypot(reachX, reachY) <= radius
            }
        }
    }

    private fun configured(shown: Shown): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(shown.locale)
            fontScale = shown.fontScale
        }
        return context.createConfigurationContext(configuration)
    }

    private enum class Reason(val title: Int?, val noteTag: String?) {
        NONE(title = null, noteTag = null),
        STORAGE_FULL(R.string.record_paused_storage_title, WatchTestTags.RECORD_STORAGE_NOTE),
        LOCATION_OFF(R.string.location_off_title, WatchTestTags.LOCATION_OFF_NOTE),
        AUTO_PAUSED(R.string.watch_auto_paused_title, noteTag = null)
    }

    private data class Shown(
        val locale: Locale,
        val reason: Reason,
        val isPaused: Boolean = true,
        val fontScale: Float = LARGEST_FONT_SCALE,
        val unit: DistanceUnit = DistanceUnit.METRIC
    ) {
        val state: WatchRecordingState
            get() = WatchRecordingFixtures.active(
                isPaused = isPaused,
                climbMeters = LONG_CLIMB_METERS,
                averageSpeedMps = FAST_MPS
            ).copy(
                storageFull = reason == Reason.STORAGE_FULL,
                locationUnavailable = reason == Reason.LOCATION_OFF,
                isAutoPaused = reason == Reason.AUTO_PAUSED
            )
    }

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f

        /** Figures with as many digits as a hike's ever have: 4,000 m or 13,000 ft, and 12 km/h. */
        const val LONG_CLIMB_METERS = 4_000.0
        const val FAST_MPS = 3.4

        /** All of Wear OS's font sizes. */
        val FONT_SCALES = listOf(0.94f, 1f, 1.06f, 1.12f, 1.18f, LARGEST_FONT_SCALE)
    }
}
