package app.openhikes.billing

import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePurchase
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.common.billing.StorePurchaseUpdate
import app.openhikes.core.common.billing.StoreSubscriptionOffer
import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.model.ProSubscription
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * Debug build only: Google Play, unless the launch asked to own OpenHikes Pro
 * (`LaunchConfig.grantsPro`, set by the debug launch parser's `ui_test_grants_pro` extra on a UI-test
 * launch). Then the account owns Pro and nothing reaches Play, so the Pro maps, and a new Pro style
 * such as Stadia satellite, can be tried on an emulator with no Play Store, as iOS's
 * `grantsPaidMaps` allows. Billed styles still need the developer's own keys in the build.
 *
 * It lives in the debug source set, with the parser that sets the flag: a release build compiles
 * neither, and binds Google Play alone (`ReleaseProGrantContractTest` checks both).
 *
 * ```
 * adb shell am start -n app.openhikes.debug/app.openhikes.MainActivity \
 *     --es ui_testing true --es ui_test_grants_pro true
 * ```
 */
@Singleton
class LaunchGrantedSubscriptionStore @Inject constructor(
    private val play: PlayBillingSubscriptionStore,
    private val launchConfigHolder: LaunchConfigHolder
) : SubscriptionStore {
    private val grantsPro: Boolean
        get() = launchConfigHolder.current.value.grantsPro

    override val purchaseUpdates: Flow<StorePurchaseUpdate> = play.purchaseUpdates

    override suspend fun ownedSubscriptions(): StoreAnswer<List<StorePurchase>> =
        if (grantsPro) StoreAnswer.Answered(listOf(GRANTED_PURCHASE)) else play.ownedSubscriptions()

    override suspend fun subscriptionOffers(productId: String): StoreAnswer<List<StoreSubscriptionOffer>> =
        if (grantsPro) StoreAnswer.Answered(emptyList()) else play.subscriptionOffers(productId)

    override suspend fun launchPurchase(productId: String, offerToken: String): StoreLaunch =
        if (grantsPro) StoreLaunch.ALREADY_OWNED else play.launchPurchase(productId, offerToken)

    override suspend fun acknowledge(purchaseToken: String): Boolean =
        if (grantsPro) true else play.acknowledge(purchaseToken)

    internal companion object {
        val GRANTED_PURCHASE = StorePurchase(
            productIds = listOf(ProSubscription.PRODUCT_ID),
            purchaseToken = "debug-launch-grant",
            state = StorePurchaseState.PURCHASED,
            isAcknowledged = true
        )
    }
}
