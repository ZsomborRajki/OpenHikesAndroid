package app.openhikes.di

import app.openhikes.core.model.SharedHikeLinkSource
import app.openhikes.core.network.di.SharedHikeLinkSourceModule
import app.openhikes.core.testing.FakeSharedHikeLinkSource
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces the `openhikes.app` fetch with [FakeSharedHikeLinkSource] in Robolectric and Hilt
 * integration tests: a link answers what the test seeded for it, and the site is never asked.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [SharedHikeLinkSourceModule::class]
)
object TestSharedHikeLinkModule {
    @Provides
    @Singleton
    fun provideFakeSharedHikeLinkSource(): FakeSharedHikeLinkSource = FakeSharedHikeLinkSource()

    @Provides
    @Singleton
    fun provideSharedHikeLinkSource(fake: FakeSharedHikeLinkSource): SharedHikeLinkSource = fake
}
