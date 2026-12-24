package app.openhikes.wear.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.wear.compose.material3.AppScaffold
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.JunctionManeuver
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchJunctionAhead
import app.openhikes.wear.follow.TrailFollowState
import java.text.NumberFormat
import java.util.Locale
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * A screen's figures follow the language its words are drawn in, never the JVM's default locale:
 * the goldens render the same on any machine, and a French watch never shows `3.6 km`.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class, qualifiers = "w227dp-h227dp-round-watch")
class WatchFiguresLocaleTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val defaultLocale: Locale = Locale.getDefault()

    @After
    fun restoreDefaultLocale() {
        Locale.setDefault(defaultLocale)
    }

    private val following = TrailFollowState(
        hikeId = "hike-1",
        title = "Thumsee Loop",
        reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.25,
            metersLeft = 3_600.0,
            nextJunction = WatchJunctionAhead(JunctionManeuver.KEEP_LEFT, 1_400.0),
            hasReachedEnd = false
        )
    )

    private fun showFollowing() {
        composeRule.setContent {
            OpenHikesWatchTheme(useDynamicColor = false) {
                AppScaffold {
                    TrailFollowScreen(
                        state = following,
                        position = remember { mutableStateOf(null) },
                        elapsedRealtimeMillis = { 0L },
                        distanceUnit = DistanceUnit.METRIC,
                        onOpenMap = {},
                        onStop = {},
                        onDismissCue = {}
                    )
                }
            }
        }
    }

    @Test
    fun anEnglishWatchShowsEnglishFiguresWhateverTheDefaultLocale() {
        Locale.setDefault(Locale.GERMANY)

        showFollowing()

        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_LEFT).assert(hasTextEqualTo("3.6\u00A0km left"))
        composeRule.onNodeWithText("25% of the trail walked").assertExists()
        scrollTo(WatchTestTags.NEXT_JUNCTION)
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION)
            .assert(hasTextEqualTo("Keep left at the fork in 1.4\u00A0km"))
    }

    @Test
    @Config(qualifiers = "fr-w227dp-h227dp-round-watch")
    fun aFrenchWatchShowsFrenchFiguresWhateverTheDefaultLocale() {
        Locale.setDefault(Locale.US)

        showFollowing()

        val quarter = NumberFormat.getPercentInstance(Locale.FRENCH).format(0.25)
        composeRule.onNodeWithTag(WatchTestTags.FOLLOW_LEFT).assert(hasTextEqualTo("Encore 3,6\u00A0km"))
        composeRule.onNodeWithText("$quarter de l’itinéraire parcouru").assertExists()
        scrollTo(WatchTestTags.NEXT_JUNCTION)
        composeRule.onNodeWithTag(WatchTestTags.NEXT_JUNCTION)
            .assert(hasTextEqualTo("Dans 1,4\u00A0km, restez à gauche à la bifurcation"))
    }

    private fun scrollTo(tag: String) {
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
    }

    private fun hasTextEqualTo(text: String) =
        SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(text)))
}
