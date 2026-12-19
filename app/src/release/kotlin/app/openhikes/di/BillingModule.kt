package app.openhikes.di

import app.openhikes.billing.PlayBillingSubscriptionStore
import app.openhikes.core.common.billing.SubscriptionStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Binds OpenHikes Pro's store straight to Google Play: a release build has no way to own Pro but
 * buying it. The debug build's module of the same name adds a launch-only grant for trying the Pro
 * maps; every test graph replaces either with a fake.
 */
@Module
@InstallIn(SingletonComponent::class)
interface BillingModule {
    @Binds
    fun bindSubscriptionStore(impl: PlayBillingSubscriptionStore): SubscriptionStore
}
