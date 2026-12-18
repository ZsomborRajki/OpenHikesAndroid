package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.height
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.FakeSubscriptionStore
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import app.openhikes.testing.isAtEnd
import app.openhikes.testing.scrollToEnd
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OpenHikes Pro end to end through the app's graph, with Google Play played by [FakeSubscriptionStore]:
 * a locked map opens the paywall, a purchase unlocks it, and a phone without Play is told so.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class ProSubscriptionJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var store: FakeSubscriptionStore

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var hikeRepository: HikeRepository

    @Before
    fun setUp() {
        hiltRule.inject()
        store.ownsNothing()
    }

    @Test
    fun aLockedMapOpensThePaywallAndBuyingProUnlocksIt() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()

            // The paywall sells what this keyless build can draw, and nothing else.
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN))
            composeRule.onNodeWithTag(
                OpenHikesTestTags.proPaywallFeature(MapStyleId.OPENHIKES_DARK)
            ).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.proPaywallFeature(MapStyleId.OPENHIKES_TERRAIN_DARK))
                .assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.proPaywallFeature(MapStyleId.STADIA_OUTDOORS))
                .assertDoesNotExist()
            scrollPaywallTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRICE), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_PRICE).assertTextEquals("$4.99 a month")
            composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).performClick()
            composeRule.waitUntilMainLooperShows { store.launches == listOf(FakeSubscriptionStore.MONTHLY_OFFER_TOKEN) }

            // Google Play reports the purchase; the paywall closes on its own and the map is unlocked.
            val purchase = FakeSubscriptionStore.proPurchase(isAcknowledged = false)
            store.ownsPro(acknowledged = false)
            runBlocking { store.deliver(StorePurchaseUpdate.Purchases(listOf(purchase))) }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows { purchase.purchaseToken in store.acknowledged }

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
            composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)) and isSelected(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilMainLooperShows {
                renderer.lastOverlayState.value?.mapStyleId == MapStyleId.OPENHIKES_DARK
            }
        }
    }

    @Test
    fun thePaywallOpensExpandedAndBackReturnsTheSheetToMapModesHalfHeight() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
            composeRule.waitForIdle()
            assertThat(sheetTopFraction()).isGreaterThan(HALF_SHEET_MIN_TOP)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_DARK)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)) and
                    SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOCKED),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_DARK)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN))
            composeRule.waitForIdle()
            assertThat(sheetTopFraction()).isLessThan(EXPANDED_SHEET_MAX_TOP)

            // Back from the paywall gives Map Modes back the height it had, with the map in view.
            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
            composeRule.waitForIdle()
            assertThat(sheetTopFraction()).isGreaterThan(HALF_SHEET_MIN_TOP)
        }
    }

    @Test
    fun aPredictiveBackFromThePaywallLeavesMyHikesWhereItWasLeft() {
        val intent = baseIntent().putExtra(LaunchConfigReader.EXTRA_SEED_HIKES, SEEDED_HIKES.toString())
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            composeRule.waitUntilAtLeastOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST), JOURNEY_WAIT_MILLIS)
            val last = runBlocking { hikeRepository.hikes.first { it.size >= SEEDED_HIKES }.last() }
            val list = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST)
            list.scrollToEnd()
            composeRule.waitForIdle()
            val rowTag = OpenHikesTestTags.hikeRow(last.id.value)
            composeRule.onNodeWithTag(rowTag).assertIsDisplayed()
            val sheetTop = sheetTopFraction()
            val rowOffset = rowOffsetInList(rowTag)

            // The list's end, wherever scrolling it left the sheet; Settings opens the paywall from there.
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("pro")
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_PRO_ROW).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN))
            composeRule.waitForIdle()
            assertThat(sheetTopFraction()).isLessThan(EXPANDED_SHEET_MAX_TOP)

            // A predictive Back from the paywall lands on Settings, and Back from there on My Hikes.
            scenario.onActivity { activity ->
                activity.onBackPressedDispatcher.dispatchOnBackStarted(backEvent(progress = 0f))
                activity.onBackPressedDispatcher.dispatchOnBackProgressed(backEvent(progress = 0.5f))
            }
            composeRule.waitForIdle()
            scenario.onActivity { activity -> activity.onBackPressedDispatcher.onBackPressed() }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            Espresso.pressBack()

            // My Hikes is back at the height and place it was left.
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST), JOURNEY_WAIT_MILLIS)
            composeRule.waitForIdle()
            assertThat(sheetTopFraction()).isWithin(SHEET_TOP_TOLERANCE).of(sheetTop)
            composeRule.onNodeWithTag(rowTag).assertIsDisplayed()
            assertThat(rowOffsetInList(rowTag)).isWithin(1f).of(rowOffset)
            assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).isAtEnd()).isTrue()
        }
    }

    @Test
    fun withoutGooglePlaySettingsStillReachesAPaywallThatSaysSo() {
        store.removeGooglePlay()
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_BUTTON), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_SCREEN).performScrollToKey("pro")
            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_PRO_ROW).performScrollTo().performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN))
            scrollPaywallTo(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE),
                JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE).assertTextEquals(
                "Google Play isn’t available on this device, so OpenHikes Pro can’t be bought here. " +
                    "Everything else in OpenHikes stays free."
            )
            scrollPaywallTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
            composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
            assertThat(store.launches).isEmpty()

            composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SETTINGS_SCREEN))
        }
    }

    private fun sheetTopFraction(): Float {
        val root = composeRule.onNodeWithTag(OpenHikesTestTags.APP_ROOT).getUnclippedBoundsInRoot()
        val sheet = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot()
        return sheet.top.value / root.height.value
    }

    private fun rowOffsetInList(rowTag: String): Float {
        val listTop = composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST).fetchSemanticsNode().positionInRoot.y
        val rowTop = composeRule.onNodeWithTag(rowTag).fetchSemanticsNode().positionInRoot.y
        return rowTop - listTop
    }

    private fun backEvent(progress: Float) = BackEventCompat(
        touchX = 0f,
        touchY = 0f,
        progress = progress,
        swipeEdge = BackEventCompat.EDGE_LEFT
    )

    private fun scrollPaywallTo(tag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToNode(hasTestTag(tag))
    }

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

        /** Map Modes rests at half height: the sheet starts below the top quarter of the window. */
        const val HALF_SHEET_MIN_TOP = 0.25f

        /** The paywall opens expanded: the sheet starts in the top tenth of the window. */
        const val EXPANDED_SHEET_MAX_TOP = 0.1f

        const val SHEET_TOP_TOLERANCE = 0.005f

        /** More than the half sheet shows, so the last one needs a scroll to the end. */
        const val SEEDED_HIKES = 12
    }
}
