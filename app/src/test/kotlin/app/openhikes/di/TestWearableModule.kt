package app.openhikes.di

import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.core.wearable.di.WearableModule
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Replaces the Play services phone-to-watch link with [FakeWearableMessageLink] in Robolectric and
 * Hilt integration tests.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [WearableModule::class]
)
interface TestWearableModule {
    @Binds
    @Singleton
    fun bindWearableMessageLink(impl: FakeWearableMessageLink): WearableMessageLink
}
