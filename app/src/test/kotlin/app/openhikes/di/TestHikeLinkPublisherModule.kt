package app.openhikes.di

import app.openhikes.core.model.HikeLinkPublisher
import app.openhikes.core.network.di.HikeLinkPublisherModule
import app.openhikes.core.testing.FakeHikeLinkPublisher
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces the `openhikes.app` saves and stops with [FakeHikeLinkPublisher] in Robolectric and
 * Hilt integration tests, so the site is never written to.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [HikeLinkPublisherModule::class]
)
object TestHikeLinkPublisherModule {
    @Provides
    @Singleton
    fun provideFakeHikeLinkPublisher(): FakeHikeLinkPublisher = FakeHikeLinkPublisher()

    @Provides
    @Singleton
    fun provideHikeLinkPublisher(fake: FakeHikeLinkPublisher): HikeLinkPublisher = fake
}
