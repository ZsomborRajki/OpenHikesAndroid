package app.openhikes.di

import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.testing.FakeSubscriptionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces Google Play Billing with [FakeSubscriptionStore] in instrumented tests, so no test on a
 * device reaches Play. The account owns nothing, as most hikers' do, so a journey
 * runs locked out of OpenHikes Pro; a test that needs Pro injects the fake and calls `ownsPro()`
 * before launching.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [BillingModule::class]
)
object AndroidTestBillingModule {
    @Provides
    @Singleton
    fun provideFakeSubscriptionStore(): FakeSubscriptionStore = FakeSubscriptionStore()

    @Provides
    fun provideSubscriptionStore(fake: FakeSubscriptionStore): SubscriptionStore = fake
}
