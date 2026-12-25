package app.openhikes.wear.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.common.watch.WaitingWalks
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchCommandRefusal
import app.openhikes.core.model.WatchCommandWait
import app.openhikes.core.model.WatchPhoneLinkState
import app.openhikes.core.model.WatchPhoneReach
import app.openhikes.core.testing.declaredAppLocaleTags
import app.openhikes.wear.R
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The notes a hiker dismisses, the phone's refusal of a button and the watch's own, on a small
 * (192 dp) round watch at the largest font size, in every language the app ships: neither the note
 * nor its *Dismiss* is cut off or splits a word.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = Application::class, qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class WatchDismissibleNoteFitTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun thePhonesRefusalsAreWholeInEveryLanguage() = assertWhole(
        tag = WatchTestTags.REFUSAL,
        reasons = WatchCommandRefusal.entries
    ) { refusal ->
        PhoneRecordingScreen(
            state = WatchPhoneLinkState(reach = WatchPhoneReach.IN_REACH, wait = WatchCommandWait(refusal = refusal)),
            distanceUnit = DistanceUnit.METRIC,
            onPress = { _, _ -> },
            onAcknowledgeRefusal = {},
            nowMonotonicMillis = { 0L }
        )
    }

    @Test
    fun theWatchsOwnRefusalsAreWholeInEveryLanguage() = assertWhole(
        tag = WatchTestTags.RECORD_REFUSAL,
        // With Location off the note offers the setting instead: WatchRecordingNoteFitTest.
        reasons = WatchStartRefusal.entries - WatchStartRefusal.LOCATION_OFF
    ) { refusal ->
        WatchRecordingScreen(
            state = WatchRecordingState.Idle(refusal = refusal),
            distanceUnit = DistanceUnit.METRIC,
            waiting = WaitingWalks(isLoaded = true),
            needsPermission = false,
            actions = WatchRecordingActions()
        )
    }

    private fun <T : Any> assertWhole(tag: String, reasons: List<T>, screen: @Composable (T) -> Unit) {
        val cases = declaredAppLocaleTags().flatMap { language -> reasons.map { language to it } }
        var shown by mutableStateOf(cases.first())
        composeRule.setContent {
            val (language, reason) = shown
            key(shown) {
                val localized = configured(language)
                CompositionLocalProvider(
                    LocalContext provides localized,
                    LocalResources provides localized.resources,
                    LocalConfiguration provides localized.resources.configuration,
                    LocalDensity provides Density(LocalDensity.current.density, LARGEST_FONT_SCALE)
                ) {
                    OpenHikesWatchTheme(useDynamicColor = false) { AppScaffold { screen(reason) } }
                }
            }
        }

        val misfits = cases.flatMap { case ->
            shown = case
            composeRule.waitForIdle()
            val (language, reason) = case
            val dismiss = configured(language).getString(R.string.refusal_dismiss)
            val list = composeRule.onNode(hasScrollToNodeAction())
            list.performScrollToNode(hasTestTag(tag))
            val note = layoutOf(composeRule.onNodeWithTag(tag).assertIsDisplayed())
            list.performScrollToNode(hasText(dismiss))
            val button = layoutOf(composeRule.onNodeWithText(dismiss, useUnmergedTree = true))
            listOf(note, button)
                .filter { it.hasVisualOverflow || splitsAWord(it, Locale.forLanguageTag(language)) }
                .map { "“${it.layoutInput.text}” for $reason in $language" }
        }

        assertThat(misfits).isEmpty()
    }

    private fun configured(language: String): Context {
        val configuration = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
            fontScale = LARGEST_FONT_SCALE
        }
        return context.createConfigurationContext(configuration)
    }

    private companion object {
        /** The largest of Wear OS's font sizes. */
        const val LARGEST_FONT_SCALE = 1.24f
    }
}
