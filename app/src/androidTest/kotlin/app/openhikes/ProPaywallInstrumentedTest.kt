package app.openhikes

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.FakeSubscriptionStore
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The OpenHikes Pro paywall on a device, with its real system bars: the price, its renewal terms and
 * Subscribe sit on screen above the navigation bar without a scroll, in the phone's sheet and the
 * tablet's side panel, and the screen passes the accessibility checks.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
class ProPaywallInstrumentedTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var store: FakeSubscriptionStore

    @Before
    fun setUp() {
        hiltRule.inject()
        store.ownsNothing()
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun thePriceTermsAndSubscribeAreOnScreenAboveTheSystemBars() {
        ActivityScenario.launch<MainActivity>(intent()).use { scenario -> checkOffer(scenario) }
    }

    /** A phone turned on its side shows the paywall in the side panel, the shortest it gets. */
    @Test
    fun inLandscapeThePriceTermsAndSubscribeStayOnScreenInTheSidePanel() {
        ActivityScenario.launch<MainActivity>(intent()).use { scenario ->
            scenario.onActivity { activity ->
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))
            checkOffer(scenario)
        }
    }

    /** Opens the paywall from a locked card in Map Modes and checks its offer where it lands. */
    private fun checkOffer(scenario: ActivityScenario<MainActivity>) {
        composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.MAP_MODES_BUTTON))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.awaitExactlyOne(
            hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)) and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED)
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()
        composeRule.awaitExactlyOne(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRICE))
        composeRule.awaitDisplayed(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.waitForIdle()

        var bottomBar = 0.dp
        scenario.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.getInsets(WindowInsetsCompat.Type.systemBars())
            bottomBar = ((insets?.bottom ?: 0) / activity.resources.displayMetrics.density).dp
        }
        val window = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
        for (tag in OFFER_TAGS) {
            composeRule.onNodeWithTag(tag).assertIsDisplayed()
            assertAbove(tag, window.bottom - bottomBar)
        }
        composeRule.onRoot().tryPerformAccessibilityChecks()
    }

    private fun assertAbove(tag: String, limit: Dp) {
        val bottom = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().bottom
        assertWithMessage("$tag ends at $bottom, above the system bars at $limit").that(bottom <= limit).isTrue()
    }

    private fun intent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        }
    }

    private companion object {
        const val LOCKED = "Requires OpenHikes Pro. Opens the subscription screen."

        val OFFER_TAGS = listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
    }
}
