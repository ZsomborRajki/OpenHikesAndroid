package app.openhikes.feature.map

import app.cash.turbine.test
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.MapStyleTapAction
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProPaywallViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val allKeys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")

    @Test
    fun thePaywallListsExactlyTheStylesTheMapLocks() = runTest {
        val notSubscribed = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = ProPaywallViewModel(notSubscribed, allKeys)

        val listed = viewModel.uiState.value.proStyles
        val locked = MapStyleCatalog.all.filter {
            it.isUsable(allKeys) && ProEntitlement.NOT_ENTITLED.tapAction(it) == MapStyleTapAction.UNLOCK
        }
        assertThat(listed).containsExactlyElementsIn(locked).inOrder()
        assertThat(listed.map { it.id }).containsExactly(
            MapStyleId.OPENHIKES_DARK,
            MapStyleId.OPENHIKES_TERRAIN_DARK,
            MapStyleId.STADIA_OUTDOORS,
            MapStyleId.STAMEN_TERRAIN,
            MapStyleId.THUNDERFOREST_OUTDOORS,
            MapStyleId.STADIA_SATELLITE
        ).inOrder()
        assertThat(viewModel.uiState.value.showsKeepsOpenStreetMapFree).isTrue()
    }

    @Test
    fun aBuildWithoutProviderKeysSellsOnlyTheMapsItCanDraw() = runTest {
        val viewModel = ProPaywallViewModel(
            FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed()),
            MapProviderKeys.Empty
        )

        val state = viewModel.uiState.value
        assertThat(state.proStyles.map { it.id })
            .containsExactly(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK)
            .inOrder()
        // Nothing listed is billed per view, so the paywall does not say Pro pays for it.
        assertThat(state.showsKeepsOpenStreetMapFree).isFalse()
    }

    @Test
    fun openingThePaywallAsksPlayAfreshAndSubscribeBuys() = runTest {
        val repository = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = ProPaywallViewModel(repository, allKeys)
        assertThat(repository.refreshCount).isEqualTo(1)

        viewModel.uiState.test {
            assertThat(awaitItem().canSubscribe).isTrue()
            viewModel.onSubscribe()
            advanceUntilIdle()
            assertThat(repository.purchaseCount).isEqualTo(1)
            assertThat(expectMostRecentItem().canSubscribe).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun withoutGooglePlayThePaywallSaysSoAndSellsNothing() = runTest {
        val repository = FakeProEntitlementRepository(
            FakeProEntitlementRepository.notSubscribed().copy(
                store = ProStoreAvailability.UNAVAILABLE,
                offerState = ProOfferState.FAILED,
                offer = null
            )
        )
        val viewModel = ProPaywallViewModel(repository, allKeys)

        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.message).isEqualTo(ProPaywallMessage.NO_GOOGLE_PLAY)
            assertThat(state.canSubscribe).isFalse()
            assertThat(state.canRestore).isFalse()
            assertThat(state.isLoadingOffer).isFalse()
            // The maps it would unlock are still listed.
            assertThat(state.proStyles).isEqualTo(MapStyleCatalog.proStyles(allKeys))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aPendingPaymentIsExplainedAndCannotBeBoughtTwice() = runTest {
        val repository = FakeProEntitlementRepository(
            FakeProEntitlementRepository.notSubscribed().copy(isPending = true)
        )
        val viewModel = ProPaywallViewModel(repository, allKeys)

        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.message).isEqualTo(ProPaywallMessage.PENDING)
            assertThat(state.canSubscribe).isFalse()
            assertThat(state.canRestore).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun anAccountOnHoldIsToldWhereToFixIt() = runTest {
        val repository = FakeProEntitlementRepository(
            FakeProEntitlementRepository.notSubscribed().copy(isOnHold = true)
        )
        val viewModel = ProPaywallViewModel(repository, allKeys)

        viewModel.uiState.test {
            val state = awaitItem()
            assertThat(state.message).isEqualTo(ProPaywallMessage.ON_HOLD)
            // Play would answer "already owned": the payment is fixed in Google Play, not here.
            assertThat(state.canSubscribe).isFalse()
            assertThat(state.showsSubscribe).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(viewModel.manageSubscriptionUrl).contains("play.google.com/store/account/subscriptions")
    }

    @Test
    fun restoreThatFindsNothingAsksForTheDialogAndOneThatFailsSaysSoOnScreen() = runTest {
        val repository = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = ProPaywallViewModel(repository, allKeys)

        viewModel.uiState.test {
            awaitItem()
            repository.restoreOutcome = ProRestoreOutcome.NOTHING_TO_RESTORE
            viewModel.onRestore()
            advanceUntilIdle()
            val nothing = expectMostRecentItem()
            assertThat(nothing.restoreOutcome).isEqualTo(ProRestoreOutcome.NOTHING_TO_RESTORE)
            assertThat(nothing.message).isNull()

            viewModel.onDismissRestoreOutcome()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().restoreOutcome).isNull()

            repository.restoreOutcome = ProRestoreOutcome.FAILED
            viewModel.onRestore()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().message).isEqualTo(ProPaywallMessage.RESTORE_FAILED)

            viewModel.onTryAgain()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().message).isNull()
            assertThat(repository.refreshCount).isEqualTo(2)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aFailedPurchaseCanBeTriedAgain() = runTest {
        val repository = FakeProEntitlementRepository(
            FakeProEntitlementRepository.notSubscribed().copy(purchase = ProPurchaseState.FAILED)
        )
        val viewModel = ProPaywallViewModel(repository, allKeys)

        viewModel.uiState.test {
            assertThat(awaitItem().message).isEqualTo(ProPaywallMessage.PURCHASE_FAILED)
            viewModel.onTryAgain()
            advanceUntilIdle()
            val retried = expectMostRecentItem()
            assertThat(retried.message).isNull()
            assertThat(retried.canSubscribe).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }
}
