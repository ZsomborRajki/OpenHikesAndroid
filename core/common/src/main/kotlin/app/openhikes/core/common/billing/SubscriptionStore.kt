package app.openhikes.core.common.billing

import kotlinx.coroutines.flow.Flow

/**
 * The seam over Google Play Billing, so the OpenHikes Pro rules in `:core:data` never touch the
 * Play Billing Library and every test runs against a fake. Production is `:app`'s Play client,
 * the only code that talks to Google Play; tests use `FakeSubscriptionStore`.
 *
 * Every call answers [StoreAnswer.Unavailable] on a device without Google Play (or where Play
 * cannot bill), and [StoreAnswer.Failed] when Play could not be reached this time. The two mean
 * different things to a hiker who may already be paying: "Play is not here" against "try again".
 */
interface SubscriptionStore {
    /**
     * What Google Play reports outside a query: a purchase finishing or being cancelled, a pending
     * one completing. Each is a hint to re-read what the account owns, never the whole answer.
     */
    val purchaseUpdates: Flow<StorePurchaseUpdate>

    /** The subscriptions this Google Account holds now, held-back (suspended) ones included. */
    suspend fun ownedSubscriptions(): StoreAnswer<List<StorePurchase>>

    /** The offers Google Play would sell this account for [productId]. */
    suspend fun subscriptionOffers(productId: String): StoreAnswer<List<StoreSubscriptionOffer>>

    /** Opens Google Play's purchase sheet for [offerToken] of [productId] over the app. */
    suspend fun launchPurchase(productId: String, offerToken: String): StoreLaunch

    /** Acknowledges a purchase; Play refunds one left unacknowledged for three days. */
    suspend fun acknowledge(purchaseToken: String): Boolean
}

/** One answer from Google Play. */
sealed interface StoreAnswer<out T> {
    data class Answered<out T>(val value: T) : StoreAnswer<T>

    /**
     * No Google Play on this device, or Play cannot bill here now (no account, an outdated or
     * blocked Play Store, an unsupported country). It says nothing about what the account owns.
     */
    data object Unavailable : StoreAnswer<Nothing>

    /** Google Play could not be reached this time; nothing is known. */
    data object Failed : StoreAnswer<Nothing>
}

/** A subscription purchase as Google Play reports it. */
data class StorePurchase(
    val productIds: List<String>,
    val purchaseToken: String,
    val state: StorePurchaseState,
    val isAcknowledged: Boolean,
    /** Held back by account hold or a pause: owned, but not to be granted. */
    val isSuspended: Boolean = false
)

enum class StorePurchaseState {
    PURCHASED,
    PENDING,
    UNSPECIFIED
}

/** One pricing phase of an offer, in the order Play bills them. */
data class StorePricingPhase(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    /** ISO 8601, such as `P1M`. */
    val billingPeriod: String,
    val recurrence: StoreRecurrence,
    val billingCycleCount: Int
)

enum class StoreRecurrence {
    /** Renews until cancelled: the base plan's phase. */
    INFINITE,

    /** Billed a set number of times, then the next phase: a trial or an introductory price. */
    FINITE,

    /** Charged once. */
    NON_RECURRING
}

/** An offer on a subscription product: a base plan, or an offer on one (such as a free trial). */
data class StoreSubscriptionOffer(
    val basePlanId: String,
    /** `null` for the base plan itself. */
    val offerId: String?,
    val offerToken: String,
    val pricingPhases: List<StorePricingPhase>
)

/** What Google Play reported after a purchase sheet or outside the app. */
sealed interface StorePurchaseUpdate {
    data class Purchases(val purchases: List<StorePurchase>) : StorePurchaseUpdate

    data object Cancelled : StorePurchaseUpdate

    data object AlreadyOwned : StorePurchaseUpdate

    data object Unavailable : StorePurchaseUpdate

    data object Failed : StorePurchaseUpdate
}

/** Whether Google Play's purchase sheet opened. Its outcome arrives as a [StorePurchaseUpdate]. */
enum class StoreLaunch {
    LAUNCHED,

    /** Play reports the account already owns it: nothing to buy, re-read what it owns. */
    ALREADY_OWNED,
    UNAVAILABLE,
    FAILED
}
