package app.openhikes.billing

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePricingPhase
import app.openhikes.core.common.billing.StorePurchase
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.common.billing.StoreRecurrence
import app.openhikes.core.common.billing.StoreSubscriptionOffer
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.review.ScreenInFront
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClient.BillingResponseCode
import com.android.billingclient.api.BillingClient.ProductType
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.acknowledgePurchase
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [SubscriptionStore] over the Google Play Billing Library: the only code in OpenHikes that talks
 * to Google Play's billing service, and the only user of `com.android.billingclient`.
 *
 * The client connects on first use and reconnects by itself (`enableAutoServiceReconnection`).
 * Pending purchases are enabled as Play requires. Subscriptions Play holds back (account hold, a
 * pause) are asked for too, so the paywall can say why Pro is locked rather than offer to sell it
 * again. A launch for UI testing never connects at all: it answers as a phone without Google Play,
 * so no test run can reach the store even if a test graph forgot to swap this class out. Neither
 * does a phone without the Play Store (an emulator image without it, a de-Googled phone): the
 * client is not even built there, and every call answers that Play cannot bill.
 *
 * It connects on every foreground (`MainActivity.onStart` refreshes the entitlement), not only for
 * hikers who have opened OpenHikes Pro: a subscription can be bought, resubscribed or redeemed
 * with a promo code in the Play Store, outside the app, and Play refunds one the app has not
 * acknowledged within three days. Only a connection on foreground acknowledges those in time.
 */
@Singleton
class PlayBillingSubscriptionStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val screenInFront: ScreenInFront,
    private val launchConfigHolder: LaunchConfigHolder,
    @MainDispatcher private val mainDispatcher: CoroutineDispatcher
) : SubscriptionStore {
    private val updates = MutableSharedFlow<StorePurchaseUpdate>(extraBufferCapacity = UPDATE_BUFFER)
    private val productDetailsById = ConcurrentHashMap<String, ProductDetails>()
    private val connectLock = Mutex()

    private val purchasesListener = PurchasesUpdatedListener { result, purchases ->
        updates.tryEmit(result.toPurchaseUpdate(purchases.orEmpty()))
    }

    private val client: BillingClient by lazy {
        BillingClient.newBuilder(context)
            .setListener(purchasesListener)
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
    }

    override val purchaseUpdates: Flow<StorePurchaseUpdate> = updates.asSharedFlow()

    /** Whether the Play Store's billing service is on this phone at all, read once (the first refresh asks). */
    private val hasPlayStore: Boolean by lazy {
        val billingService = Intent(PLAY_BILLING_BIND_ACTION).setPackage(PLAY_STORE_PACKAGE)
        context.packageManager.queryIntentServices(billingService, PackageManager.ResolveInfoFlags.of(0)).isNotEmpty()
    }

    override suspend fun ownedSubscriptions(): StoreAnswer<List<StorePurchase>> = whenConnected {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(ProductType.SUBS)
            .includeSuspendedSubscriptions(true)
            .build()
        val result = client.queryPurchasesAsync(params)
        result.billingResult.answer { result.purchasesList.map { it.toStorePurchase() } }
    }

    override suspend fun subscriptionOffers(productId: String): StoreAnswer<List<StoreSubscriptionOffer>> =
        whenConnected {
            val result = client.queryProductDetails(productDetailsParams(productId))
            result.billingResult.answer {
                val details = result.productDetailsList.orEmpty().firstOrNull { it.productId == productId }
                if (details == null) {
                    productDetailsById.remove(productId)
                    emptyList()
                } else {
                    productDetailsById[productId] = details
                    details.subscriptionOfferDetails.orEmpty().map { it.toStoreOffer() }
                }
            }
        }

    override suspend fun launchPurchase(productId: String, offerToken: String): StoreLaunch {
        val details = productDetailsById[productId]
        val connected = connect()
        return when {
            connected != BillingResponseCode.OK -> connected.toLaunch()
            details == null -> StoreLaunch.FAILED
            else -> {
                val params = BillingFlowParams.newBuilder()
                    .setProductDetailsParamsList(
                        listOf(
                            BillingFlowParams.ProductDetailsParams.newBuilder()
                                .setProductDetails(details)
                                .setOfferToken(offerToken)
                                .build()
                        )
                    )
                    .build()
                // The sheet opens over the screen in front, which is read on the main thread only.
                withContext(mainDispatcher) {
                    screenInFront.activity?.let { client.launchBillingFlow(it, params).responseCode.toLaunch() }
                } ?: StoreLaunch.FAILED
            }
        }
    }

    override suspend fun acknowledge(purchaseToken: String): Boolean {
        if (connect() != BillingResponseCode.OK) return false
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchaseToken).build()
        return client.acknowledgePurchase(params).responseCode == BillingResponseCode.OK
    }

    private suspend fun <T> whenConnected(query: suspend () -> StoreAnswer<T>): StoreAnswer<T> =
        when (val code = connect()) {
            BillingResponseCode.OK -> query()
            else -> code.toFailedAnswer()
        }

    /** Connects once, then reports the connection's state; Play reconnects a dropped one itself. */
    private suspend fun connect(): Int {
        if (launchConfigHolder.current.value.isUiTesting || !hasPlayStore) {
            return BillingResponseCode.BILLING_UNAVAILABLE
        }
        return connectLock.withLock {
            if (client.isReady) {
                BillingResponseCode.OK
            } else {
                withTimeoutOrNull(CONNECT_TIMEOUT_MILLIS) { startConnection() }
                    ?: BillingResponseCode.SERVICE_UNAVAILABLE
            }
        }
    }

    private suspend fun startConnection(): Int = suspendCancellableCoroutine { continuation ->
        val answered = AtomicBoolean(false)
        client.startConnection(
            object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    if (answered.compareAndSet(false, true)) continuation.resume(billingResult.responseCode)
                }

                override fun onBillingServiceDisconnected() {
                    if (answered.compareAndSet(false, true)) {
                        continuation.resume(BillingResponseCode.SERVICE_DISCONNECTED)
                    }
                }
            }
        )
    }

    private fun productDetailsParams(productId: String): QueryProductDetailsParams =
        QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(productId)
                        .setProductType(ProductType.SUBS)
                        .build()
                )
            )
            .build()

    private companion object {
        // The billing library declares this query in its manifest, so the Play Store is visible.
        const val PLAY_BILLING_BIND_ACTION = "com.android.vending.billing.InAppBillingService.BIND"
        const val PLAY_STORE_PACKAGE = "com.android.vending"
        const val CONNECT_TIMEOUT_MILLIS = 30_000L
        const val UPDATE_BUFFER = 16
    }
}

private inline fun <T> BillingResult.answer(value: () -> T): StoreAnswer<T> =
    if (responseCode == BillingResponseCode.OK) StoreAnswer.Answered(value()) else responseCode.toFailedAnswer()

/**
 * Play cannot bill on this device now (no Play Store, a blocked or outdated one, no Google Account,
 * an unsupported country) against every other code. Neither says what the account owns, so neither
 * is remembered as a "no" (see `DefaultProEntitlementRepository`).
 */
private fun Int.toFailedAnswer(): StoreAnswer<Nothing> = when (this) {
    BillingResponseCode.BILLING_UNAVAILABLE, BillingResponseCode.FEATURE_NOT_SUPPORTED -> StoreAnswer.Unavailable
    else -> StoreAnswer.Failed
}

private fun Int.toLaunch(): StoreLaunch = when (this) {
    BillingResponseCode.OK -> StoreLaunch.LAUNCHED
    BillingResponseCode.ITEM_ALREADY_OWNED -> StoreLaunch.ALREADY_OWNED
    BillingResponseCode.BILLING_UNAVAILABLE, BillingResponseCode.FEATURE_NOT_SUPPORTED -> StoreLaunch.UNAVAILABLE
    else -> StoreLaunch.FAILED
}

private fun BillingResult.toPurchaseUpdate(purchases: List<Purchase>): StorePurchaseUpdate = when (responseCode) {
    BillingResponseCode.OK -> StorePurchaseUpdate.Purchases(purchases.map { it.toStorePurchase() })
    BillingResponseCode.USER_CANCELED -> StorePurchaseUpdate.Cancelled
    BillingResponseCode.ITEM_ALREADY_OWNED -> StorePurchaseUpdate.AlreadyOwned
    BillingResponseCode.BILLING_UNAVAILABLE,
    BillingResponseCode.FEATURE_NOT_SUPPORTED -> StorePurchaseUpdate.Unavailable
    else -> StorePurchaseUpdate.Failed
}

private fun Purchase.toStorePurchase(): StorePurchase = StorePurchase(
    productIds = productsList.map { it.productId },
    purchaseToken = purchaseToken,
    state = when (purchaseState) {
        Purchase.PurchaseState.PURCHASED -> StorePurchaseState.PURCHASED
        Purchase.PurchaseState.PENDING -> StorePurchaseState.PENDING
        else -> StorePurchaseState.UNSPECIFIED
    },
    isAcknowledged = isAcknowledged,
    isSuspended = isSuspended
)

private fun ProductDetails.SubscriptionOfferDetails.toStoreOffer(): StoreSubscriptionOffer = StoreSubscriptionOffer(
    basePlanId = basePlanId,
    offerId = offerId,
    offerToken = offerToken,
    pricingPhases = pricingPhases.pricingPhaseList.map { phase ->
        StorePricingPhase(
            formattedPrice = phase.formattedPrice,
            priceAmountMicros = phase.priceAmountMicros,
            billingPeriod = phase.billingPeriod,
            recurrence = when (phase.recurrenceMode) {
                ProductDetails.RecurrenceMode.INFINITE_RECURRING -> StoreRecurrence.INFINITE
                ProductDetails.RecurrenceMode.FINITE_RECURRING -> StoreRecurrence.FINITE
                else -> StoreRecurrence.NON_RECURRING
            },
            billingCycleCount = phase.billingCycleCount
        )
    }
)
