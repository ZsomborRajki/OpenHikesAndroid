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
 * tests, so no test reaches Play. The account starts subscribed, so journeys that pick a Pro map
 * style pick it; a test about Pro itself injects the fake and changes what it owns.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [BillingModule::class]
)
object TestBillingModule {
    @Provides
    @Singleton
    fun provideFakeSubscriptionStore(): FakeSubscriptionStore = FakeSubscriptionStore().apply { ownsPro() }

    @Provides
    fun provideSubscriptionStore(fake: FakeSubscriptionStore): SubscriptionStore = fake
}
