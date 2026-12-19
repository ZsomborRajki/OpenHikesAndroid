package app.openhikes.core.testing

import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePricingPhase
import app.openhikes.core.common.billing.StorePurchase
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.common.billing.StoreRecurrence
import app.openhikes.core.common.billing.StoreSubscriptionOffer
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.model.ProSubscription
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * In-memory [SubscriptionStore] so no test, and no UI-test launch, ever reaches Google Play.
 *
 * Starts owning nothing, with the monthly base plan on sale. A test sets what the account owns
 * ([ownsPro], [ownsNothing], [owned]), what Play offers ([offers]), whether Play is on the device
 * ([removeGooglePlay]), and plays Play's side of a purchase with [deliver]. [holdNextOwnedQuery]
 * keeps a query unanswered until the test answers it, to order answers.
 */
class FakeSubscriptionStore : SubscriptionStore {
    private val updates = MutableSharedFlow<StorePurchaseUpdate>(extraBufferCapacity = 64)
    private val heldOwnedQueries = ArrayDeque<CompletableDeferred<StoreAnswer<List<StorePurchase>>>>()
    private val launchedTokens = mutableListOf<String>()
    private val acknowledgedTokens = mutableListOf<String>()

    /** What [ownedSubscriptions] answers. */
    @Volatile
    var owned: StoreAnswer<List<StorePurchase>> = StoreAnswer.Answered(emptyList())

    /** What [subscriptionOffers] answers. */
    @Volatile
    var offers: StoreAnswer<List<StoreSubscriptionOffer>> = StoreAnswer.Answered(listOf(MONTHLY_BASE_PLAN))

    /** What [launchPurchase] answers. */
    @Volatile
    var launchResult: StoreLaunch = StoreLaunch.LAUNCHED

    /** When `false`, every acknowledgement fails. */
    @Volatile
    var acknowledgesPurchases: Boolean = true

    /** How many times [ownedSubscriptions] was asked. */
    @Volatile
    var ownedQueryCount: Int = 0
        private set

    override val purchaseUpdates: Flow<StorePurchaseUpdate> = updates.asSharedFlow()

    /** Offer tokens of every purchase sheet opened, in order. */
    val launches: List<String>
        get() = synchronized(launchedTokens) { launchedTokens.toList() }

    /** Purchase tokens acknowledged, in order. */
    val acknowledged: List<String>
        get() = synchronized(acknowledgedTokens) { acknowledgedTokens.toList() }

    fun ownsPro(acknowledged: Boolean = true) {
        owned = StoreAnswer.Answered(listOf(proPurchase(isAcknowledged = acknowledged)))
    }

    fun ownsNothing() {
        owned = StoreAnswer.Answered(emptyList())
    }

    /** A device without Google Play: every call answers that Play is not here. */
    fun removeGooglePlay() {
        owned = StoreAnswer.Unavailable
        offers = StoreAnswer.Unavailable
        launchResult = StoreLaunch.UNAVAILABLE
    }

    /** The next [ownedSubscriptions] call waits until the returned deferred is completed. */
    fun holdNextOwnedQuery(): CompletableDeferred<StoreAnswer<List<StorePurchase>>> {
        val held = CompletableDeferred<StoreAnswer<List<StorePurchase>>>()
        synchronized(heldOwnedQueries) { heldOwnedQueries.addLast(held) }
        return held
    }

    /** Plays Google Play reporting [update], as its purchases listener would. */
    suspend fun deliver(update: StorePurchaseUpdate) {
        updates.emit(update)
    }

    override suspend fun ownedSubscriptions(): StoreAnswer<List<StorePurchase>> {
        ownedQueryCount += 1
        val held = synchronized(heldOwnedQueries) { heldOwnedQueries.removeFirstOrNull() }
        return held?.await() ?: owned
    }

    override suspend fun subscriptionOffers(productId: String): StoreAnswer<List<StoreSubscriptionOffer>> = offers

    override suspend fun launchPurchase(productId: String, offerToken: String): StoreLaunch {
        synchronized(launchedTokens) { launchedTokens += offerToken }
        return launchResult
    }

    /** Like Play, an acknowledged purchase is reported acknowledged by every later [ownedSubscriptions]. */
    override suspend fun acknowledge(purchaseToken: String): Boolean {
        if (!acknowledgesPurchases) return false
        synchronized(acknowledgedTokens) { acknowledgedTokens += purchaseToken }
        val current = owned
        if (current is StoreAnswer.Answered) {
            owned = StoreAnswer.Answered(
                current.value.map { if (it.purchaseToken == purchaseToken) it.copy(isAcknowledged = true) else it }
            )
        }
        return true
    }

    companion object {
        const val PRO_PURCHASE_TOKEN = "fake-pro-purchase-token"
        const val MONTHLY_PRICE = "$4.99"
        const val MONTHLY_OFFER_TOKEN = "fake-monthly-offer"
        const val FREE_WEEK_OFFER_TOKEN = "fake-free-week-offer"
        private const val MONTHLY_PRICE_MICROS = 4_990_000L

        private val monthlyPhase = StorePricingPhase(
            formattedPrice = MONTHLY_PRICE,
            priceAmountMicros = MONTHLY_PRICE_MICROS,
            billingPeriod = "P1M",
            recurrence = StoreRecurrence.INFINITE,
            billingCycleCount = 0
        )

        /** The monthly base plan, renewing until cancelled. */
        val MONTHLY_BASE_PLAN = StoreSubscriptionOffer(
            basePlanId = ProSubscription.BASE_PLAN_ID,
            offerId = null,
            offerToken = MONTHLY_OFFER_TOKEN,
            pricingPhases = listOf(monthlyPhase)
        )

        /** A one-week free trial on the monthly base plan. */
        val FREE_WEEK_TRIAL = StoreSubscriptionOffer(
            basePlanId = ProSubscription.BASE_PLAN_ID,
            offerId = "free-week",
            offerToken = FREE_WEEK_OFFER_TOKEN,
            pricingPhases = listOf(
                StorePricingPhase(
                    formattedPrice = "Free",
                    priceAmountMicros = 0L,
                    billingPeriod = "P1W",
                    recurrence = StoreRecurrence.FINITE,
                    billingCycleCount = 1
                ),
                monthlyPhase
            )
        )

        fun proPurchase(
            state: StorePurchaseState = StorePurchaseState.PURCHASED,
            isAcknowledged: Boolean = true,
            isSuspended: Boolean = false,
            purchaseToken: String = PRO_PURCHASE_TOKEN
        ): StorePurchase = StorePurchase(
            productIds = listOf(ProSubscription.PRODUCT_ID),
            purchaseToken = purchaseToken,
            state = state,
            isAcknowledged = isAcknowledged,
            isSuspended = isSuspended
        )
    }
}
