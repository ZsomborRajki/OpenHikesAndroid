package app.openhikes.di

import app.openhikes.billing.PlayBillingSubscriptionStore
import app.openhikes.core.common.billing.SubscriptionStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Binds OpenHikes Pro's store to Google Play. Every test graph replaces this module with a fake.
 */
@Module
@InstallIn(SingletonComponent::class)
interface BillingModule {
    @Binds
    fun bindSubscriptionStore(impl: PlayBillingSubscriptionStore): SubscriptionStore
}
