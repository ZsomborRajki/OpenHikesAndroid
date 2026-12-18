package app.openhikes.feature.map

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.model.LegalLinks
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.ProBillingPeriod
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProPaywallScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val keys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")
    private val manageUrl = FakeProEntitlementRepository().manageSubscriptionUrl

    @Test
    fun listsEveryProMapThenThePriceRenewalAndTheButtonThatBuysIt() {
        var subscribed = false
        val opened = mutableListOf<String>()
        setPaywall(
            state = ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed()
            ),
            onSubscribe = { subscribed = true },
            onOpenUrl = { opened += it }
        )

        for (style in MapStyleCatalog.proStyles(keys)) {
            scrollTo(OpenHikesTestTags.proPaywallFeature(style.id))
            composeRule.onNodeWithTag(OpenHikesTestTags.proPaywallFeature(style.id)).assertIsDisplayed()
        }
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_KEEPS_OSM_FREE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_KEEPS_OSM_FREE).assertIsDisplayed()

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_PRICE).assertTextEquals("$4.99 a month")
        composeRule.onNodeWithText("Renews automatically", substring = true).assertIsDisplayed()
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
            .assertIsEnabled()
            .assertTextEquals("Subscribe")
            .performClick()
        assertThat(subscribed).isTrue()

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_MANAGE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MANAGE).performClick()
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_TERMS)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_TERMS).performClick()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_PRIVACY).performClick()
        val english = LegalLinks.PageLanguage.ENGLISH
        assertThat(opened).containsExactly(manageUrl, english.termsUrl, english.privacyPolicyUrl).inOrder()
    }

    @Test
    fun theSatelliteRowNamesTheMapAndSaysItCannotBeKeptOffline() {
        setPaywall(
            state = ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed()
            )
        )

        val satelliteRow = OpenHikesTestTags.proPaywallFeature(MapStyleCatalog.stadiaSatellite.id)
        scrollTo(satelliteRow)
        composeRule.onNodeWithTag(satelliteRow)
            .assertIsDisplayed()
            .assertTextEquals(
                "Stadia Satellite",
                "Satellite imagery with road and place names. Needs a connection, and can’t be saved for offline use."
            )
        // A build without the Stadia key sells no Stadia map.
        assertThat(MapStyleCatalog.proStyles(MapProviderKeys(thunderforestApiKey = "t-key")))
            .doesNotContain(MapStyleCatalog.stadiaSatellite)
    }

    @Test
    fun aFreeTrialSaysHowLongItIsAndWhatFollowsIt() {
        val trial = FakeProEntitlementRepository.MONTHLY_OFFER.copy(
            offerToken = "trial",
            freeTrial = ProBillingPeriod(1, ProBillingPeriod.Unit.WEEK)
        )
        setPaywall(
            ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed().copy(offer = trial)
            )
        )

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_PRICE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_PRICE)
            .assertTextEquals("Free for 1 week, then $4.99 a month")
        composeRule.onNodeWithText("before the free trial ends", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertTextEquals("Start Free Trial")
    }

    @Test
    fun withoutGooglePlayItSaysSoHonestlyAndNothingCanBeBought() {
        setPaywall(
            ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = ProStatus(
                    entitlement = ProEntitlement.NOT_ENTITLED,
                    store = ProStoreAvailability.UNAVAILABLE,
                    offerState = ProOfferState.FAILED
                )
            )
        )

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
            .assertTextEquals(
                "Google Play isn’t available on this device, so OpenHikes Pro can’t be bought here. " +
                    "Everything else in OpenHikes stays free."
            )
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_RESTORE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_RESTORE).assertIsNotEnabled()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MANAGE).assertDoesNotExist()
    }

    @Test
    fun aPendingPaymentIsExplainedAndTheButtonWaits() {
        setPaywall(
            ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed().copy(isPending = true)
            )
        )

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
            .assertTextEquals("Your payment is pending. Pro unlocks as soon as Google Play confirms it.")
        scrollTo(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE)
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertIsNotEnabled()
    }

    @Test
    fun anAccountOnHoldIsSentToGooglePlayToFixThePaymentAndOffersNoSubscribe() {
        val opened = mutableListOf<String>()
        setPaywall(
            ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed().copy(isOnHold = true)
            ),
            onOpenUrl = { opened += it }
        )

        scrollTo(OpenHikesTestTags.PRO_PAYWALL_MESSAGE)
        composeRule.onNodeWithText("Your subscription is on hold", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SUBSCRIBE).assertDoesNotExist()
        composeRule.onAllNodesWithText("Manage in Google Play")[0].performClick()
        assertThat(opened).containsExactly(manageUrl)
    }

    @Test
    fun aRestoreThatFindsNothingOpensTheDialogAndOkClosesIt() {
        var dismissed = false
        setPaywall(
            ProPaywallUiState(
                proStyles = MapStyleCatalog.proStyles(keys),
                status = FakeProEntitlementRepository.notSubscribed(),
                restoreOutcome = ProRestoreOutcome.NOTHING_TO_RESTORE
            ),
            onDismissRestoreOutcome = { dismissed = true }
        )

        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_NOTHING_TO_RESTORE).assertIsDisplayed()
        composeRule.onNodeWithText("No previous purchase was found", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("OK").performClick()
        assertThat(dismissed).isTrue()
    }

    @Test
    fun theRouteClosesItselfOnceProIsUnlocked() {
        val repository = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = ProPaywallViewModel(repository, keys)
        var unlocked = 0
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                ProPaywallRoute(onClose = {}, onUnlocked = { unlocked += 1 }, viewModel = viewModel)
            }
        }
        composeRule.waitForIdle()
        assertThat(unlocked).isEqualTo(0)

        repository.setEntitlement(ProEntitlement.ENTITLED)
        composeRule.waitUntil { unlocked == 1 }
    }

    @Test
    fun aTrialLengthReadsInTheHikersLanguage() {
        assertThat(formatTrialLength(ProBillingPeriod(7, ProBillingPeriod.Unit.DAY), Locale.US)).isEqualTo("7 days")
        assertThat(formatTrialLength(ProBillingPeriod(1, ProBillingPeriod.Unit.MONTH), Locale.GERMANY))
            .isEqualTo("1 Monat")
    }

    private fun scrollTo(tag: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.PRO_PAYWALL_SCREEN).performScrollToNode(hasTestTag(tag))
    }

    private fun setPaywall(
        state: ProPaywallUiState,
        onSubscribe: () -> Unit = {},
        onOpenUrl: (String) -> Unit = {},
        onDismissRestoreOutcome: () -> Unit = {}
    ) {
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                ProPaywallScreen(
                    uiState = state,
                    onClose = {},
                    onSubscribe = onSubscribe,
                    onRestore = {},
                    onOpenUrl = onOpenUrl,
                    manageSubscriptionUrl = manageUrl,
                    onDismissRestoreOutcome = onDismissRestoreOutcome
                )
            }
        }
    }
}
