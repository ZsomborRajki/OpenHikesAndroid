package app.openhikes.billing

import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.billing.StoreAnswer
import app.openhikes.core.common.billing.StoreLaunch
import app.openhikes.core.common.billing.StorePurchaseState
import app.openhikes.core.model.ProSubscription
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.review.ScreenInFront
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LaunchGrantedSubscriptionStoreTest {
    @Test
    fun aDebugLaunchThatGrantsProOwnsItWithoutGooglePlay() = runTest {
        val config = LaunchConfigReader.fromArguments(
            mapOf(
                LaunchConfigReader.EXTRA_UI_TESTING to "true",
                LaunchConfigReader.EXTRA_GRANTS_PRO to "true"
            )
        )
        assertThat(config.grantsPro).isTrue()
        val store = store(config)

        val owned = store.ownedSubscriptions()
        val purchase = (owned as StoreAnswer.Answered).value.single()
        assertThat(purchase.productIds).containsExactly(ProSubscription.PRODUCT_ID)
        assertThat(purchase.state).isEqualTo(StorePurchaseState.PURCHASED)
        assertThat(purchase.isAcknowledged).isTrue()
        assertThat(store.launchPurchase(ProSubscription.PRODUCT_ID, "offer")).isEqualTo(StoreLaunch.ALREADY_OWNED)
    }

    @Test
    fun withoutTheGrantItIsGooglePlay() = runTest {
        // A UI-test launch never reaches Play, so Play's side answers that it cannot bill.
        val store = store(LaunchConfig(isUiTesting = true))

        assertThat(store.ownedSubscriptions()).isEqualTo(StoreAnswer.Unavailable)
    }

    @Test
    fun theGrantIsOnlyReadOnAUiTestLaunch() {
        val config = LaunchConfigReader.fromArguments(mapOf(LaunchConfigReader.EXTRA_GRANTS_PRO to "true"))

        assertThat(config).isEqualTo(LaunchConfig.Production)
    }

    private fun kotlinx.coroutines.test.TestScope.store(config: LaunchConfig): LaunchGrantedSubscriptionStore {
        val holder = LaunchConfigHolder(config)
        val play = PlayBillingSubscriptionStore(
            context = ApplicationProvider.getApplicationContext(),
            screenInFront = ScreenInFront(),
            launchConfigHolder = holder,
            mainDispatcher = StandardTestDispatcher(testScheduler)
        )
        return LaunchGrantedSubscriptionStore(play, holder)
    }
}
