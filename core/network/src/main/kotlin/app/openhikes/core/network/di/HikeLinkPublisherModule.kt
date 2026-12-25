package app.openhikes.core.network.di

import app.openhikes.core.model.HikeLinkPublisher
import app.openhikes.core.network.LaunchAwareHikeLinkPublisher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Where a hike's link is saved and stopped, in a module of its own so a journey can put a seeded
 * fake in its place without replacing every other network binding.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class HikeLinkPublisherModule {
    @Binds
    @Singleton
    internal abstract fun bindHikeLinkPublisher(impl: LaunchAwareHikeLinkPublisher): HikeLinkPublisher
}
