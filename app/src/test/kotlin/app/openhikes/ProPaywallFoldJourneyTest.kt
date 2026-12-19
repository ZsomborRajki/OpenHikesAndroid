package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpRect
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.FakeSubscriptionStore
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The OpenHikes Pro paywall at the window sizes hikers have, through the app's shell: its price,
 * renewal terms and Subscribe on screen without a scroll, pinned under the list in the expanded
 * sheet and in a landscape phone's side panel, and leading the screen where the window is too short
 * to pin them over a whole feature row of list. Before the offer was pinned, every landscape window
 * and 200% text put Subscribe below the fold. Native graphics measures real glyphs, so the terms
 * wrap where they would on a phone.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = JourneyApplication_Application::class, qualifiers = "w360dp-h780dp-port")
class ProPaywallFoldJourneyTest {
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
    }

    @Test
    fun aNarrowPhoneShowsThePriceAndSubscribeInTheExpandedSheet() = launchPaywall {
        assertOfferOnScreen(Arrangement.PINNED)
        subscribe()
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w360dp-h780dp-port", fontScale = 2.0f)
    fun aNarrowPhoneAtDoubleTextStillShowsThePriceAndSubscribe() = launchPaywall {
        assertOfferOnScreen(Arrangement.PINNED)
        subscribe()
    }

    /**
     * Map Modes opens at half height and the paywall raises the sheet to expanded as it opens:
     * every frame of the way the offer stays where it is in the expanded sheet, pinned, rather than
     * being placed for the half-height sheet it starts in.
     */
    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w360dp-h780dp-port", fontScale = 2.0f)
    fun openedFromHalfHeightAtDoubleTextTheOfferStaysPinnedWhileTheSheetRises() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            openLockedMapCard {
                composeRule.mainClock.autoAdvance = false
            }
            val sheetTops = mutableListOf<Float>()
            repeat(SETTLE_FRAMES) { frame ->
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                if (composeRule.onAllNodesWithTag(
                        OpenHikesTestTags.PRO_PAYWALL_PRICE
                    ).fetchSemanticsNodes().isEmpty()
                ) {
                    return@repeat
                }
                sheetTops += bounds(OpenHikesTestTags.MAP_SHEET).top.value
                assertWithMessage("frame $frame, sheet top at ${sheetTops.last()}dp: the price sits under the list")
                    .that(bounds(OpenHikesTestTags.PRO_PAYWALL_PRICE).top)
                    .isAtLeast(bounds(OpenHikesTestTags.PRO_PAYWALL_LIST).bottom)
            }
            composeRule.mainClock.autoAdvance = true
            assertWithMessage("the paywall opened in a lower sheet that then rose").that(sheetTops.first())
                .isGreaterThan(sheetTops.last())
            assertOfferOnScreen(Arrangement.PINNED)
        }
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w800dp-h400dp-land")
    fun aLandscapePhoneShowsThePriceAndSubscribeInTheSidePanel() = launchPaywall {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertIsDisplayed()
        // Without Robolectric's missing bars the panel is too short to pin and the offer leads
        // (ProPaywallOfferPlacementTest's 800×400 panel): only what holds on both is asserted.
        assertOfferOnScreen(arrangement = null)
        subscribe()
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w780dp-h360dp-land")
    fun theShortestLandscapePhoneShowsThePriceAndSubscribe() = launchPaywall {
        // Robolectric's window has no status or gesture bar, so its panel is 48dp taller than a
        // phone's and pins the offer, where on a phone, with the bars, the offer leads
        // (ProPaywallOfferPlacementTest's 780×360 panel). Only what holds on both is asserted.
        assertOfferOnScreen(arrangement = null)
        subscribe()
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
    fun aLandscapePhoneAtDoubleTextLeadsWithThePriceAndScrollsToSubscribe() = launchPaywall {
        // The offer alone is taller than the panel: it leads, the price first, and the panel
        // scrolls on to Subscribe and then the features.
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRICE), JOURNEY_WAIT_MILLIS)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        assertArrangement(Arrangement.LEADS)
        scrollPaywallTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        subscribe()
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h430dp-port")
    fun halfOfASplitScreenLeadsWithThePriceAndSubscribe() = launchPaywall {
        // Pinned, the offer would leave less than a feature row of list: it leads instead.
        assertOfferOnScreen(Arrangement.LEADS)
        subscribe()
    }

    private fun launchPaywall(check: () -> Unit) {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            openLockedMapCard()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN))
            composeRule.waitForIdle()
            check()
        }
    }

    /** Opens Map Modes and taps a locked map, doing [beforeTap] just before the tap. */
    private fun openLockedMapCard(beforeTap: () -> Unit = {}) {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)) and
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.waitForIdle()
        beforeTap()
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()
    }

    /**
     * The price, its terms and Subscribe lie wholly on screen before any scroll, placed as
     * [arrangement] says where it is given.
     */
    private fun assertOfferOnScreen(arrangement: Arrangement?) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRICE), JOURNEY_WAIT_MILLIS)
        OFFER_TAGS.forEach(::assertWhollyOnScreen)
        arrangement?.let(::assertArrangement)
    }

    private fun assertArrangement(arrangement: Arrangement) {
        val list = bounds(OpenHikesTestTags.PRO_PAYWALL_LIST)
        val price = bounds(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        when (arrangement) {
            Arrangement.PINNED ->
                assertWithMessage("the price sits under the list").that(price.top).isAtLeast(list.bottom)
            Arrangement.LEADS ->
                assertWithMessage("the price leads the list").that(price.bottom).isAtMost(list.top)
        }
    }

    /** Where the offer sits: under the list, or at the top with the list after it. */
    private enum class Arrangement { PINNED, LEADS }

    private fun subscribe() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE) and isEnabled(),
            JOURNEY_WAIT_MILLIS
        )
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).performClick()
        composeRule.waitUntilMainLooperShows { store.launches == listOf(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN) }
        assertThat(store.launches).containsExactly(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN)
    }

    /** Within the window and the sheet or side panel the paywall is shown in. */
    private fun assertWhollyOnScreen(tag: String) {
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
        val node = bounds(tag)
        val window = bounds(OpenHikesTestTags.APP_ROOT)
        val container = bounds(containerTag())
        assertWithMessage("$tag at $node within the window $window and its container $container")
            .that(
                node.top >= maxOf(window.top, container.top) &&
                    node.bottom <= minOf(window.bottom, container.bottom)
            )
            .isTrue()
    }

    private fun containerTag(): String =
        if (composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).fetchSemanticsNodes().isEmpty()) {
            OpenHikesTestTags.MAP_SHEET
        } else {
            OpenHikesTestTags.MAP_SIDE_PANEL
        }

    private fun scrollPaywallTo(tag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun baseIntent(): Intent {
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

        /** Frames for the sheet to rise from half height to expanded and settle: two seconds. */
        const val SETTLE_FRAMES = 120

        val OFFER_TAGS = listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
    }
}
