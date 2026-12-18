package app.openhikes.di

import app.openhikes.core.common.billing.SubscriptionStore
import app.openhikes.core.testing.FakeSubscriptionStore
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces Google Play Billing with [FakeSubscriptionStore] in Robolectric and Hilt integration
 * tests, so no test reaches Play. The account owns nothing, as most hikers' do, so a journey
 * runs locked out of OpenHikes Pro; a test that needs Pro injects the fake and calls `ownsPro()`
 * before launching.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [BillingModule::class]
)
object TestBillingModule {
    @Provides
    @Singleton
    fun provideFakeSubscriptionStore(): FakeSubscriptionStore = FakeSubscriptionStore()

    @Provides
    fun provideSubscriptionStore(fake: FakeSubscriptionStore): SubscriptionStore = fake
}
