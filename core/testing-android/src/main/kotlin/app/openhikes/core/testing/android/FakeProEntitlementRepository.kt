package app.openhikes.core.testing.android

import app.openhikes.core.data.ProEntitlementRepository
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProOffer
import app.openhikes.core.model.ProOfferState
import app.openhikes.core.model.ProPurchaseState
import app.openhikes.core.model.ProRestoreOutcome
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.ProStoreAvailability
import app.openhikes.core.model.ProSubscription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory [ProEntitlementRepository] for ViewModel and screen tests: a test sets the status, and
 * reads what the code under test asked for. Defaults to a hiker Google Play has said "no" to, with
 * the monthly offer on sale, as most hikers are: a test that needs Pro passes [subscribed].
 */
class FakeProEntitlementRepository(initial: ProStatus = notSubscribed()) : ProEntitlementRepository {
    private val state = MutableStateFlow(initial)

    override val status: StateFlow<ProStatus> = state.asStateFlow()

    override val entitlement: Flow<ProEntitlement> = state.map { it.entitlement }.distinctUntilChanged()

    override val manageSubscriptionUrl: String = ProSubscription.manageUrl(PACKAGE_NAME)

    /** What [restore] answers. */
    var restoreOutcome: ProRestoreOutcome = ProRestoreOutcome.NOTHING_TO_RESTORE

    var refreshCount: Int = 0
        private set

    var purchaseCount: Int = 0
        private set

    fun setEntitlement(entitlement: ProEntitlement) {
        state.update { it.copy(entitlement = entitlement) }
    }

    fun setStatus(status: ProStatus) {
        state.value = status
    }

    override fun refresh() {
        refreshCount += 1
    }

    override suspend fun purchase() {
        purchaseCount += 1
        state.update { it.copy(purchase = ProPurchaseState.IN_PROGRESS) }
    }

    override suspend fun restore(): ProRestoreOutcome = restoreOutcome

    override fun dismissPurchaseFailure() {
        state.update { it.copy(purchase = ProPurchaseState.IDLE) }
    }

    companion object {
        const val PACKAGE_NAME = "app.openhikes"

        val MONTHLY_OFFER = ProOffer(
            offerToken = "fake-monthly-offer",
            formattedPrice = "$4.99",
            billingPeriod = ProSubscription.BILLING_PERIOD
        )

        fun subscribed(): ProStatus = ProStatus(
            entitlement = ProEntitlement.ENTITLED,
            store = ProStoreAvailability.AVAILABLE,
            offerState = ProOfferState.READY,
            offer = MONTHLY_OFFER
        )

        fun notSubscribed(): ProStatus = subscribed().copy(entitlement = ProEntitlement.NOT_ENTITLED)
    }
}
