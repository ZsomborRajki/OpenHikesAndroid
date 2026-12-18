package app.openhikes.di

import app.openhikes.billing.LaunchGrantedSubscriptionStore
import app.openhikes.core.common.billing.SubscriptionStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Binds OpenHikes Pro's store to Google Play, behind the debug build's launch-only grant
 * ([LaunchGrantedSubscriptionStore]). The release build's module of the same name binds Google
 * Play alone; every test graph replaces either with a fake.
 */
@Module
@InstallIn(SingletonComponent::class)
interface BillingModule {
    @Binds
    fun bindSubscriptionStore(impl: LaunchGrantedSubscriptionStore): SubscriptionStore
}
