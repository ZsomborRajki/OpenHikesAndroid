package app.openhikes.feature.map

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The paywall's offer pinned under its list, in the room the shell gives the screen on real windows,
 * with the Google Play build's full list: every style a keyed build sells and *Keeps OpenStreetMap
 * Free*. Native graphics measures real glyphs, so the terms wrap where they would on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class ProPaywallBodyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var hostView: View
    private val keys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")
    private val forSale = FakeProEntitlementRepository.notSubscribed()

    @Test
    fun onA360dpPhoneThePriceTermsAndSubscribeAreOnScreenUnderTheList() {
        var subscribed = false
        setPaywall(PHONE_360_SHEET, onSubscribe = { subscribed = true })

        assertOfferPinned()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsEnabled().performClick()
        assertThat(subscribed).isTrue()
    }

    @Test
    fun inALandscapePhonesSidePanelTheOfferStaysPinned() {
        setPaywall(LANDSCAPE_PANEL)

        assertOfferPinned()
    }

    @Test
    fun inTheShortestLandscapePanelTheOfferStaysPinnedOverAListThatStillScrolls() {
        setPaywall(SHORT_LANDSCAPE_PANEL)

        assertOfferPinned()
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN).height()).isAtLeast(MIN_LIST_HEIGHT)
    }

    @Test
    fun atDoubleTextOnAPhoneTheOfferStaysPinnedAndTheListScrolls() {
        setPaywall(PHONE_360_SHEET, fontScale = LARGE_FONT_SCALE)

        assertOfferPinned()
    }

    @Test
    fun atDoubleTextInALandscapePanelEverythingScrollsTogetherAndSubscribeIsAScrollAway() {
        var subscribed = false
        setPaywall(LANDSCAPE_PANEL, fontScale = LARGE_FONT_SCALE, onSubscribe = { subscribed = true })

        // Pinned, the offer would be taller than the panel: it goes back after the features instead,
        // and the list runs to the panel's edge.
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertDoesNotExist()
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN).bottom.value).isWithin(1f).of(hostBounds().bottom.value)
        scrollListTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsEnabled().performClick()
        assertThat(subscribed).isTrue()
        scrollListTo(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
    }

    @Test
    fun theDividerShowsOnlyWhileTheListGoesOnUnderTheOffer() {
        setPaywall(PHONE_360_SHEET)
        val subscribe = bounds(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertIsDisplayed()

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToKey("legal")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertDoesNotExist()
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)).isEqualTo(subscribe)
    }

    @Test
    fun talkBackReadsTheListThenThePriceTheTermsAndSubscribe() {
        enableScreenReader()
        setPaywall(PHONE_360_SHEET)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToKey("legal")
        composeRule.waitForIdle()

        val order = listOf(
            OpenHikesTestTags.PRO_PAYWALL_TERMS,
            OpenHikesTestTags.PRO_PAYWALL_PRIVACY,
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
        assertThat(readingOrder(order)).containsExactlyElementsIn(order).inOrder()
    }

    @Test
    fun whileThePriceLoadsTheCheckAndAWaitingSubscribeArePinned() {
        setPaywall(PHONE_360_SHEET, status = forSale.copy(offer = null, offerState = ProOfferState.LOADING))

        assertWhollyOnScreen(composeRule.onNodeWithText("Checking your subscription."))
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
    }

    @Test
    fun aPriceThatCannotBeHadIsSaidBesideTheButtonWithTryAgain() {
        var retries = 0
        setPaywall(
            PHONE_360_SHEET,
            status = forSale.copy(offer = null, offerState = ProOfferState.FAILED),
            onTryAgain = { retries += 1 }
        )

        assertMessagePinned()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
        assertWhollyOnScreen(composeRule.onNodeWithText("Try Again")).performClick()
        assertThat(retries).isEqualTo(1)
    }

    @Test
    fun withoutGooglePlayTheReasonAndTheDisabledButtonArePinned() {
        setPaywall(
            PHONE_360_SHEET,
            status = ProStatus(
                entitlement = ProEntitlement.NOT_ENTITLED,
                store = ProStoreAvailability.UNAVAILABLE,
                offerState = ProOfferState.FAILED
            )
        )

        assertMessagePinned()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
    }

    @Test
    fun aPendingPaymentIsExplainedBesideTheWaitingButton() {
        setPaywall(PHONE_360_SHEET, status = forSale.copy(isPending = true))

        assertMessagePinned()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
    }

    @Test
    fun anAccountOnHoldKeepsManageInGooglePlayWhereSubscribeWouldBe() {
        setPaywall(PHONE_360_SHEET, status = forSale.copy(isOnHold = true))

        assertMessagePinned()
        assertWhollyOnScreen(composeRule.onNodeWithText("Manage in Google Play"))
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertDoesNotExist()
    }

    @Test
    fun aFailedPurchaseIsSaidBesideAButtonThatCanTryAgain() {
        setPaywall(PHONE_360_SHEET, status = forSale.copy(purchase = ProPurchaseState.FAILED))

        assertMessagePinned()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsEnabled()
    }

    @Test
    fun aRestoreUnderWayLeavesTheOfferPinnedAndRestoreWaitingAtTheListsEnd() {
        setPaywall(PHONE_360_SHEET, isRestoring = true)
        assertOfferPinned()
        scrollListTo(OpenHikesTestTags.PRO_PAYWALL_RESTORE)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_RESTORE).assertIsNotEnabled()
    }

    @Test
    fun aRestoreThatFailedIsSaidBesideTheOffer() {
        setPaywall(PHONE_360_SHEET, restoreOutcome = ProRestoreOutcome.FAILED)

        assertMessagePinned()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsEnabled()
    }

    @Test
    fun anAlreadySubscribedAccountSeesThePriceAndADisabledButton() {
        setPaywall(PHONE_360_SHEET, status = FakeProEntitlementRepository.subscribed())

        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
    }

    /**
     * The price, its terms and Subscribe are all on screen without a scroll, under the list, and stay
     * where they are while the list scrolls to its end.
     */
    private fun assertOfferPinned() {
        val pinned = listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
        pinned.forEach(::assertWhollyOnScreen)
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        val before = pinned.map(::bounds)

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToKey("legal")
        composeRule.waitForIdle()

        assertThat(pinned.map(::bounds)).isEqualTo(before)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
    }

    private fun assertMessagePinned() {
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
    }

    /** [tag] sits under the scrolling list rather than in it. */
    private fun assertListAboveOffer(tag: String) {
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN).bottom).isAtMost(bounds(tag).top)
    }

    private fun assertWhollyOnScreen(tag: String): SemanticsNodeInteraction =
        assertWhollyOnScreen(composeRule.onNodeWithTag(tag))

    private fun assertWhollyOnScreen(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        node.assertIsDisplayed()
        val bounds = node.getUnclippedBoundsInRoot()
        val host = hostBounds()
        assertWithMessage("$bounds lies within the screen's $host")
            .that(bounds.top >= host.top && bounds.bottom <= host.bottom)
            .isTrue()
        return node
    }

    private fun scrollListTo(tag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun bounds(tag: String): DpRect = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun hostBounds(): DpRect = bounds(HOST_TAG)

    private fun DpRect.height() = bottom - top

    /** Turns TalkBack on as far as Compose can tell, so it works out the reading order it would give it. */
    private fun enableScreenReader() {
        val manager = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /**
     * The order TalkBack reads the nodes tagged [tags] in, from the next-node links Compose hands
     * the screen reader (and repeats under an extra for tests).
     */
    private fun readingOrder(tags: List<String>): List<String> {
        val provider = hostView.accessibilityNodeProvider
        val tagById = tags.associateBy { tag -> composeRule.onNodeWithTag(tag).fetchSemanticsNode().id }
        val next = tagById.keys.associateWith { id ->
            provider.createAccessibilityNodeInfo(id)?.extras?.getInt(TRAVERSAL_BEFORE_EXTRA, -1) ?: -1
        }
        val first = tagById.keys.single { id -> id !in next.values }
        return generateSequence(first) { id -> next.getValue(id).takeIf { it in tagById } }
            .map(tagById::getValue)
            .toList()
    }

    private fun setPaywall(
        size: DpSize,
        fontScale: Float = 1f,
        status: ProStatus = forSale,
        isRestoring: Boolean = false,
        restoreOutcome: ProRestoreOutcome? = null,
        onSubscribe: () -> Unit = {},
        onTryAgain: () -> Unit = {}
    ) {
        val state = ProPaywallUiState(
            proStyles = MapStyleCatalog.proStyles(keys),
            status = status,
            isRestoring = isRestoring,
            restoreOutcome = restoreOutcome
        )
        composeRule.setContent {
            hostView = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(size).testTag(HOST_TAG)) {
                        ProPaywallScreen(
                            uiState = state,
                            onClose = {},
                            onSubscribe = onSubscribe,
                            onRestore = {},
                            onOpenUrl = {},
                            manageSubscriptionUrl = FakeProEntitlementRepository().manageSubscriptionUrl,
                            onTryAgain = onTryAgain
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val HOST_TAG = "paywall-host"
        const val LARGE_FONT_SCALE = 2f
        const val TRAVERSAL_BEFORE_EXTRA = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
        val MIN_LIST_HEIGHT = 48.dp

        /**
         * The expanded sheet's room on a 360×780dp phone (a Galaxy S24 at its default display size):
         * the window less the sheet's 16dp top margin, its 48dp drag handle and a 48dp three-button
         * navigation bar.
         */
        val PHONE_360_SHEET = DpSize(360.dp, 668.dp)

        /**
         * The side panel on an 800×400dp landscape phone: 42% of the width, and the height less a
         * 24dp status bar, a 24dp gesture bar, the panel's 12dp margins and its 16dp top padding.
         */
        val LANDSCAPE_PANEL = DpSize(326.dp, 312.dp)

        /** The same panel on a 780×360dp landscape phone (a Galaxy S24 turned on its side). */
        val SHORT_LANDSCAPE_PANEL = DpSize(318.dp, 272.dp)
    }
}
