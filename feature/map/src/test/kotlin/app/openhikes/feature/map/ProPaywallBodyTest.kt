package app.openhikes.feature.map

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
    private var uiState by mutableStateOf(ProPaywallUiState(proStyles = emptyList()))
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
    fun inALandscapePhonesSidePanelTheWholeOfferLeadsOnScreen() {
        setPaywall(LANDSCAPE_PANEL)

        // With everything Google Play asks for beside the price, pinning would leave a dp less
        // than a feature row of list: the offer leads, all of it on screen.
        assertOfferLeads()
        OFFER.forEach(::assertWhollyOnScreen)
    }

    @Test
    fun aPinnedOfferLeavesAWholeFeatureRowOfListAboveIt() {
        // The tightest window that still pins.
        setPaywall(PHONE_360_SHEET, fontScale = LARGE_FONT_SCALE)

        val strip = bounds(OpenHikesTestTags.PRO_PAYWALL_LIST).height()
        scrollListTo(OpenHikesTestTags.proPaywallFeature(MapStyleCatalog.proStyles(keys).first().id))
        assertThat(
            strip
        ).isAtLeast(bounds(OpenHikesTestTags.proPaywallFeature(MapStyleCatalog.proStyles(keys).first().id)).height())
    }

    @Test
    fun aListThatFitsKeepsThePinnedOfferRightUnderItsEnd() {
        // A build without map keys sells two maps: the whole list fits over the offer on a tall phone.
        setPaywall(PHONE_411_SHEET, providerKeys = MapProviderKeys())

        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_PRICE, listGoesOn = false)
        // Under the list's last line and its bottom spacing, not across the sheet's empty room.
        assertThat(
            bounds(OpenHikesTestTags.PRO_PAYWALL_PRICE).top - bounds(OpenHikesTestTags.PRO_PAYWALL_PRIVACY).bottom
        )
            .isAtMost(LIST_END_TO_PRICE)
        OFFER.forEach(::assertWhollyOnScreen)
    }

    @Test
    fun inTheShortestLandscapePanelTheOfferLeadsAndTheFeaturesFollowIt() {
        setPaywall(SHORT_LANDSCAPE_PANEL)

        // Pinned, the offer would leave less than a feature row of list: it leads instead.
        assertOfferLeads()
        listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        ).forEach(::assertWhollyOnScreen)
        scrollBodyTo(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
    }

    @Test
    fun atDoubleTextOnAPhoneTheOfferStaysPinnedAndTheListScrolls() {
        setPaywall(PHONE_360_SHEET, fontScale = LARGE_FONT_SCALE)

        assertOfferPinned()
    }

    @Test
    fun atDoubleTextInALandscapePanelTheOfferLeadsAndSubscribeFollowsTheTerms() {
        var subscribed = false
        setPaywall(LANDSCAPE_PANEL, fontScale = LARGE_FONT_SCALE, onSubscribe = { subscribed = true })

        // The offer alone is taller than the panel: it starts the panel, the price first, and the
        // body runs to the panel's edge.
        assertOfferLeads()
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN).bottom.value).isWithin(1f).of(hostBounds().bottom.value)
        scrollBodyTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsEnabled().performClick()
        assertThat(subscribed).isTrue()
        scrollBodyTo(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
    }

    @Test
    fun aFailureWhileScrolledIntoTheFeaturesBringsTheOfferBackIntoView() {
        setPaywall(SHORT_LANDSCAPE_PANEL)
        scrollBodyTo(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotDisplayed()

        uiState = uiState.copy(status = forSale.copy(purchase = ProPurchaseState.FAILED))
        composeRule.waitForIdle()

        // Taller than the panel now, the offer is back from its top: the reason first.
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        assertWhollyOnScreen(composeRule.onNodeWithText("Try Again"))
    }

    @Test
    fun aMessageThatArrivesIsSaidToTalkBack() {
        setPaywall(PHONE_360_SHEET)

        uiState = uiState.copy(status = forSale.copy(isPending = true))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun aMessageThatArrivesWhilePinnedKeepsTheOfferPinnedOnAPhone() {
        setPaywall(PHONE_360_SHEET)
        val list = bounds(OpenHikesTestTags.PRO_PAYWALL_LIST)

        uiState = uiState.copy(status = forSale.copy(purchase = ProPurchaseState.FAILED))
        composeRule.waitForIdle()

        assertMessagePinned()
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_LIST).top).isEqualTo(list.top)
        listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        ).forEach(::assertWhollyOnScreen)
    }

    @Test
    fun talkBackReadsALeadingOfferFirstAsItIsShown() {
        enableScreenReader()
        setPaywall(SHORT_LANDSCAPE_PANEL)

        val offer = listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
        assertThat(readingOrder(offer)).containsExactlyElementsIn(offer).inOrder()

        // Only what is on screen is in TalkBack's order: scrolled until the list's heading shows
        // under Subscribe, Subscribe leads to it.
        scrollBodyBy(HEADING_INTO_VIEW)
        val onward = mapOf(
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE to
                composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE),
            HEADING to composeRule.onNodeWithText(HEADING)
        )
        assertThat(readingOrder(onward)).containsExactlyElementsIn(onward.keys).inOrder()
    }

    @Test
    fun theDividerShowsOnlyWhileTheListGoesOnUnderTheOffer() {
        setPaywall(PHONE_360_SHEET)
        val subscribe = bounds(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertIsDisplayed()

        scrollListToItsEnd()

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertDoesNotExist()
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)).isEqualTo(subscribe)
    }

    @Test
    fun talkBackReadsTheListThenThePriceTheTermsAndSubscribe() {
        enableScreenReader()
        setPaywall(PHONE_360_SHEET)
        scrollListTo(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)

        val order = listOf(
            OpenHikesTestTags.PRO_PAYWALL_TERMS,
            OpenHikesTestTags.PRO_PAYWALL_PRIVACY,
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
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
        assertWhollyOnScreen(
            composeRule.onNode(
                hasText("Manage in Google Play") and !hasTestTag(OpenHikesTestTags.PRO_PAYWALL_MANAGE)
            )
        )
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
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
        pinned.forEach(::assertWhollyOnScreen)
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        val before = pinned.map(::bounds)

        scrollListToItsEnd()

        assertThat(pinned.map(::bounds)).isEqualTo(before)
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_PRIVACY)
    }

    private fun assertMessagePinned() {
        assertWhollyOnScreen(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        assertListAboveOffer(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
    }

    /** [tag] sits under the scrolling list rather than in it, with the divider while [listGoesOn]. */
    private fun assertListAboveOffer(tag: String, listGoesOn: Boolean = true) {
        assertThat(bounds(OpenHikesTestTags.PRO_PAYWALL_LIST).bottom).isAtMost(bounds(tag).top)
        val divider = composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW)
        if (listGoesOn) divider.assertIsDisplayed() else divider.assertDoesNotExist()
    }

    /** The offer starts the body, above the list, with no divider: it scrolls with the list. */
    private fun assertOfferLeads() {
        val body = bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN)
        val price = bounds(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        assertThat(price.top).isAtLeast(body.top)
        assertThat(price.bottom).isAtMost(bounds(OpenHikesTestTags.PRO_PAYWALL_LIST).top)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW).assertDoesNotExist()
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

    /** Scrolls the list a pinned offer sits under. */
    private fun scrollListTo(tag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_LIST).performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun scrollListToItsEnd() {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_LIST)
            .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, Float.MAX_VALUE) }
        composeRule.waitForIdle()
    }

    /**
     * Scrolls the whole body until [tag] is in it, as a hiker does where the offer leads. Asked of
     * the body, `performScrollToNode` scrolls only the list nearest the node, which is the list
     * itself, laid out at its full height there.
     */
    private fun scrollBodyTo(tag: String) {
        val body = bounds(OpenHikesTestTags.PRO_PAYWALL_SCREEN)
        val target = bounds(tag)
        val distance = when {
            target.bottom > body.bottom -> target.bottom - body.bottom
            target.top < body.top -> target.top - body.top
            else -> 0.dp
        }
        scrollBodyBy(distance)
    }

    private fun scrollBodyBy(distance: Dp) {
        val pixels = with(composeRule.density) { distance.toPx() }
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN)
            .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, pixels) }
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
    private fun readingOrder(tags: List<String>): List<String> =
        readingOrder(tags.associateWith { tag -> composeRule.onNodeWithTag(tag) })

    private fun readingOrder(nodes: Map<String, SemanticsNodeInteraction>): List<String> {
        val provider = hostView.accessibilityNodeProvider
        val tagById = nodes.entries.associate { (name, node) -> node.fetchSemanticsNode().id to name }
        fun next(id: Int) = provider.createAccessibilityNodeInfo(id)?.extras?.getInt(TRAVERSAL_BEFORE_EXTRA, -1) ?: -1
        // The next tagged node TalkBack reaches from each, past any untagged ones between them.
        val nextTagged = tagById.keys.associateWith { id ->
            generateSequence(next(id)) { other -> next(other).takeIf { other !in tagById && other != -1 } }
                .take(MAX_TRAVERSAL_STEPS)
                .firstOrNull { it in tagById || it == -1 }
                ?: -1
        }
        val first = tagById.keys.single { id -> id !in nextTagged.values }
        return generateSequence(first) { id -> nextTagged.getValue(id).takeIf { it in tagById } }
            .map(tagById::getValue)
            .toList()
    }

    private fun setPaywall(
        size: DpSize,
        fontScale: Float = 1f,
        providerKeys: MapProviderKeys = keys,
        status: ProStatus = forSale,
        isRestoring: Boolean = false,
        restoreOutcome: ProRestoreOutcome? = null,
        onSubscribe: () -> Unit = {},
        onTryAgain: () -> Unit = {}
    ) {
        uiState = ProPaywallUiState(
            proStyles = MapStyleCatalog.proStyles(providerKeys),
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
                            uiState = uiState,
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

        /** The list's bottom spacing, the divider and the offer's top padding, with some slack. */
        val LIST_END_TO_PRICE = 40.dp

        /** The price and everything Google Play asks to be said beside it, and the action. */
        val OFFER = listOf(
            OpenHikesTestTags.PRO_PAYWALL_PRICE,
            OpenHikesTestTags.PRO_PAYWALL_RENEWAL,
            OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE,
            OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE
        )
        const val LARGE_FONT_SCALE = 2f
        const val TRAVERSAL_BEFORE_EXTRA = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
        const val MAX_TRAVERSAL_STEPS = 200
        const val HEADING = "Read the ground you hike on"
        val HEADING_INTO_VIEW = 80.dp

        /**
         * The expanded sheet's room on a 360×780dp phone (a Galaxy S24 at its default display size):
         * the window less the sheet's 16dp top margin, its 48dp drag handle and a 48dp three-button
         * navigation bar.
         */
        val PHONE_360_SHEET = DpSize(360.dp, 668.dp)

        /** The expanded sheet's room on a 411×891dp phone, measured the same way. */
        val PHONE_411_SHEET = DpSize(411.dp, 779.dp)

        /**
         * The side panel on an 800×400dp landscape phone: 42% of the width, and the height less a
         * 24dp status bar, a 24dp gesture bar, the panel's 12dp margins and its 16dp top padding.
         */
        val LANDSCAPE_PANEL = DpSize(326.dp, 312.dp)

        /** The same panel on a 780×360dp landscape phone (a Galaxy S24 turned on its side). */
        val SHORT_LANDSCAPE_PANEL = DpSize(318.dp, 272.dp)
    }
}
