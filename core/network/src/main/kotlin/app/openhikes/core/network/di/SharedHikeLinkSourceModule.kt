package app.openhikes.core.network.di

import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.network.LaunchAwareSharedHikeLinkSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Where a shared hike's link is fetched from, in a module of its own so a journey can put a
 * seeded fake in its place without replacing every other network binding.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SharedHikeLinkSourceModule {
    @Binds
    @Singleton
    internal abstract fun bindSharedHikeLinkSource(impl: LaunchAwareSharedHikeLinkSource): SharedHikeLinkSource
}
