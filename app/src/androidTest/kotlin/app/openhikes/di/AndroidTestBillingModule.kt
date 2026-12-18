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
 * device reaches Play. The account starts subscribed, so journeys that pick a Pro map
 * style pick it; a test about Pro itself injects the fake and changes what it owns.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [BillingModule::class]
)
object AndroidTestBillingModule {
    @Provides
    @Singleton
    fun provideFakeSubscriptionStore(): FakeSubscriptionStore = FakeSubscriptionStore().apply { ownsPro() }

    @Provides
    fun provideSubscriptionStore(fake: FakeSubscriptionStore): SubscriptionStore = fake
}
