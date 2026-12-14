package app.openhikes.core.wearable.di

import app.openhikes.core.common.watch.WearableMessageLink
import app.openhikes.core.wearable.DataLayerMessageLink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the Play services phone-to-watch link. Tests replace this module with a fake link.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WearableModule {
    @Binds
    @Singleton
    fun bindWearableMessageLink(impl: DataLayerMessageLink): WearableMessageLink
}
