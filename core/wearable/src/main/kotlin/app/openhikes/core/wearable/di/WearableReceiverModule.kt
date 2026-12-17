package app.openhikes.core.wearable.di

import app.openhikes.core.common.watch.WearableLinkReceiver
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/**
 * Declares the set of [WearableLinkReceiver]s, empty unless an app adds one. Apart from
 * [WearableModule] so a test that replaces the link keeps the set.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WearableReceiverModule {
    @Multibinds
    fun receivers(): Set<WearableLinkReceiver>
}
