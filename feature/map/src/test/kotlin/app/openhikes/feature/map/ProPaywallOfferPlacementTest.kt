package app.openhikes.feature.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProBillingPeriod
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
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The paywall's guarantee as a property, for every window in [WINDOWS] at 1x and 200% text: whatever
 * state the paywall opens in and whatever states follow it while it stays open, after each one the
 * price and the action, or the message that explains their absence, are on screen without a scroll
 * (or, where the offer alone is taller than the body, the offer starts at the body's top), and the
 * arrangement is the one the paywall opens in for that state: it depends on the window and the
 * current state alone, never on the path taken.
 *
 * Every state is opened fresh first, as the reference. Then one walk through a de Bruijn sequence
 * changes the state in place through every sequence of three states, without reopening, and
 * before each change to what the offer shows it scrolls to the paywall's end, as a hiker reading
 * the features would be.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp")
class ProPaywallOfferPlacementTest(
    private val windowName: String,
    widthDp: Int,
    heightDp: Int,
    private val fontScale: Float
) {
    // Value classes cannot be the runner's parameters, so the size comes as two numbers.
    private val window = DpSize(widthDp.dp, heightDp.dp)

    @get:Rule
    val composeRule = createComposeRule()

    private var uiState by mutableStateOf(PaywallState.LOADING.uiState())
    private var opening by mutableIntStateOf(0)

    @Test
    fun theOfferIsOnScreenAfterEveryChangeAndPlacedByTheCurrentStateAlone() {
        setPaywall()
        val opened = PaywallState.entries.associateWith { state ->
            opening += 1
            show(state, step = "opened in $state")
        }

        val walk = deBruijn(PaywallState.entries, WALK_ORDER)
        assertThat(walk).hasSize(PaywallState.entries.size * PaywallState.entries.size * PaywallState.entries.size + 2)
        assertThat(walk.windowed(WALK_ORDER).toSet()).hasSize(walk.size - 2)
        var previous = PaywallState.entries.last()
        walk.forEachIndexed { index, state ->
            val step = "step $index of the walk (…${walk.subList(maxOf(0, index - 2), index + 1)})"
            // A hiker reading the features when the offer changes: it has to come back into view.
            if (state.offerShown() != previous.offerShown()) scrollToTheEnd()
            previous = state
            val placement = show(state, step)
            // The divider over a pinned offer goes once the hiker has scrolled the list to its end,
            // so after a scroll only the offer itself is compared.
            assertWithMessage("$windowName at ${fontScale}x, $step: placed as when opened in $state")
                .that(placement - MORE_BELOW)
                .isEqualTo(opened.getValue(state) - MORE_BELOW)
        }
    }

    /** Shows [state] in the paywall already open, checks the guarantee, and returns its placement. */
    private fun show(state: PaywallState, step: String): Map<String, DpRect> {
        uiState = state.uiState()
        composeRule.waitForIdle()
        val context = "$windowName at ${fontScale}x, $step"
        val required = state.required.map { it to node(it) }
        val body = composeRule.onNode(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN)).getUnclippedBoundsInRoot()
        val host = composeRule.onNode(hasTestTag(HOST_TAG)).getUnclippedBoundsInRoot()
        val bounds = required.map { (name, node) ->
            assertWithMessage("$context: $name is composed")
                .that(composeRule.onAllNodes(MATCHERS.getValue(name)).fetchSemanticsNodes().size)
                .isEqualTo(1)
            name to node.getUnclippedBoundsInRoot()
        }
        // A message's card starts its padding above the message.
        val offerTop = bounds.minOf { it.second.top } - if (MESSAGE in state.required) CARD_PADDING else 0.dp
        val offerBottom = bounds.maxOf { it.second.bottom }
        if (OFFER_TOP_PADDING + (offerBottom - offerTop) <= host.bottom - body.top) {
            for ((name, rect) in bounds) {
                assertWithMessage("$context: $name at $rect lies on screen within $body, $host")
                    .that(rect.top >= body.top && rect.bottom <= host.bottom)
                    .isTrue()
                assertWithMessage("$context: $name is displayed").that(node(name).isDisplayed()).isTrue()
            }
        } else {
            // Taller than the body: the offer leads, from the body's top.
            assertWithMessage("$context: the offer, taller than the body $body, starts at its top")
                .that((offerTop - body.top).value)
                .isWithin(DP_TOLERANCE)
                .of(OFFER_TOP_PADDING.value)
            val first = required.first().first
            assertWithMessage(
                "$context: $first, the offer's first, is displayed"
            ).that(node(first).isDisplayed()).isTrue()
        }
        return bounds.toMap() + (MORE_BELOW to moreBelow())
    }

    /**
     * Scrolls the paywall to its last line: the list, which scrolls where the offer is pinned, and
     * the body, which scrolls where the offer leads.
     */
    private fun scrollToTheEnd() {
        for (tag in listOf(OpenHikesTestTags.PRO_PAYWALL_LIST, OpenHikesTestTags.PRO_PAYWALL_SCREEN)) {
            composeRule.onNode(hasTestTag(tag))
                .performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, Float.MAX_VALUE) }
            composeRule.waitForIdle()
        }
        assertWithMessage("$windowName at ${fontScale}x: scrolled to the paywall's end")
            .that(node(PRIVACY).isDisplayed())
            .isTrue()
    }

    private fun moreBelow(): DpRect {
        val nodes = composeRule.onAllNodes(hasTestTag(OpenHikesTestTags.PRO_PAYWALL_MORE_BELOW))
        return if (nodes.fetchSemanticsNodes().isEmpty()) NONE else nodes[0].getUnclippedBoundsInRoot()
    }

    private fun node(name: String): SemanticsNodeInteraction = composeRule.onNode(MATCHERS.getValue(name))

    private fun setPaywall() {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                OpenHikesTheme(dynamicColor = false) {
                    Box(modifier = Modifier.size(window).testTag(HOST_TAG)) {
                        key(opening) {
                            ProPaywallScreen(
                                uiState = uiState,
                                onClose = {},
                                onSubscribe = {},
                                onRestore = {},
                                onOpenUrl = {},
                                manageSubscriptionUrl = FakeProEntitlementRepository().manageSubscriptionUrl
                            )
                        }
                    }
                }
            }
        }
    }

    /** The states the paywall can be in, and what of the offer each must keep on screen. */
    enum class PaywallState(val status: ProStatus, val required: List<String>, val restoreFailed: Boolean = false) {
        LOADING(
            forSale.copy(offer = null, offerState = ProOfferState.LOADING),
            listOf(CHECKING, STAYS_FREE, SUBSCRIBE)
        ),
        PRICED(forSale, listOf(PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE)),
        FREE_TRIAL(
            forSale.copy(offer = forSale.offer?.copy(freeTrial = ProBillingPeriod(1, ProBillingPeriod.Unit.WEEK))),
            listOf(PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE)
        ),
        PRICE_UNAVAILABLE(
            forSale.copy(offer = null, offerState = ProOfferState.FAILED),
            listOf(MESSAGE, TRY_AGAIN, STAYS_FREE, SUBSCRIBE)
        ),
        NO_GOOGLE_PLAY(
            ProStatus(
                entitlement = ProEntitlement.NOT_ENTITLED,
                store = ProStoreAvailability.UNAVAILABLE,
                offerState = ProOfferState.FAILED
            ),
            listOf(MESSAGE, SUBSCRIBE)
        ),
        PURCHASE_PENDING(forSale.copy(isPending = true), listOf(MESSAGE, PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE)),
        PURCHASE_FAILED(
            forSale.copy(purchase = ProPurchaseState.FAILED),
            listOf(MESSAGE, TRY_AGAIN, PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE)
        ),
        RESTORE_FAILED(
            forSale,
            listOf(MESSAGE, TRY_AGAIN, PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE),
            restoreFailed = true
        ),
        ON_HOLD(forSale.copy(isOnHold = true), listOf(MESSAGE, MANAGE_IN_MESSAGE, PRICE, RENEWAL, STAYS_FREE)),
        SUBSCRIBED(FakeProEntitlementRepository.subscribed(), listOf(PRICE, RENEWAL, STAYS_FREE, SUBSCRIBE));

        /** What the offer shows, which the paywall brings back into view when it changes. */
        fun offerShown(): List<Any?> = uiState().run { listOf(message, offer, isLoadingOffer, showsSubscribe) }

        fun uiState() = ProPaywallUiState(
            proStyles = MapStyleCatalog.proStyles(KEYS),
            status = status,
            restoreOutcome = if (restoreFailed) ProRestoreOutcome.FAILED else null
        )
    }

    companion object {
        private const val HOST_TAG = "paywall-host"
        private const val WALK_ORDER = 3
        private val OFFER_TOP_PADDING = 8.dp
        private val CARD_PADDING = 16.dp
        private const val DP_TOLERANCE = 0.5f
        private val NONE = DpRect(0.dp, 0.dp, 0.dp, 0.dp)
        private val KEYS = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")
        private val forSale = FakeProEntitlementRepository.notSubscribed()

        private const val PRICE = "price"
        private const val RENEWAL = "renewal"
        private const val STAYS_FREE = "stays free"
        private const val SUBSCRIBE = "subscribe"
        private const val MESSAGE = "message"
        private const val CHECKING = "checking"
        private const val TRY_AGAIN = "try again"
        private const val MANAGE_IN_MESSAGE = "manage beside the message"
        private const val MORE_BELOW = "more below"
        private const val PRIVACY = "privacy"

        private val MATCHERS: Map<String, SemanticsMatcher> = mapOf(
            PRICE to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRICE),
            RENEWAL to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_RENEWAL),
            STAYS_FREE to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_STAYS_FREE),
            PRIVACY to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_PRIVACY),
            SUBSCRIBE to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE),
            MESSAGE to hasTestTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE),
            CHECKING to hasText("Checking your subscription."),
            TRY_AGAIN to (hasText("Try Again") and hasClickAction()),
            MANAGE_IN_MESSAGE to (
                hasText("Manage in Google Play") and hasClickAction() and
                    !hasTestTag(OpenHikesTestTags.PRO_PAYWALL_MANAGE)
                )
        )

        /**
         * The windows the paywall is shown in, as the room the shell gives the screen: the sheet's
         * room is the window less its 16dp top margin, its 48dp drag handle and a 48dp navigation
         * bar; a side panel is 42% of the window's width less its margins, and its height less
         * the status bar, the gesture bar, its margins and its top padding. Half of a split phone
         * screen is short enough to get the side panel too, the narrowest the paywall is shown in.
         */
        private val WINDOWS = listOf(
            "360×780 phone" to DpSize(360.dp, 668.dp),
            "411×891 phone" to DpSize(411.dp, 779.dp),
            "411×430 split-screen half" to DpSize(162.dp, 342.dp),
            "800×400 landscape panel" to DpSize(326.dp, 312.dp),
            "780×360 landscape panel" to DpSize(318.dp, 272.dp),
            "640×360 landscape panel" to DpSize(258.dp, 272.dp)
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} at {3}x")
        fun windows(): List<Array<Any>> = WINDOWS.flatMap { (name, size) ->
            listOf(1f, 2f).map { scale -> arrayOf(name, size.width.value.toInt(), size.height.value.toInt(), scale) }
        }

        /** A sequence over [symbols] holding every sequence of [order] of them once, in a row. */
        fun <T> deBruijn(symbols: List<T>, order: Int): List<T> {
            val k = symbols.size
            val a = IntArray(k * order)
            val out = mutableListOf<Int>()
            fun db(t: Int, p: Int) {
                if (t > order) {
                    if (order % p == 0) for (i in 1..p) out += a[i]
                } else {
                    a[t] = a[t - p]
                    db(t + 1, p)
                    for (j in a[t - p] + 1 until k) {
                        a[t] = j
                        db(t + 1, t)
                    }
                }
            }
            db(1, 1)
            // Cyclic: the first order - 1 again close the sequences that wrap round.
            return (out + out.take(order - 1)).map(symbols::get)
        }
    }
}
