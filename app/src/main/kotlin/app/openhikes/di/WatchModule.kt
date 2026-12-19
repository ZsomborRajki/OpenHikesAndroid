package app.openhikes.di

import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.watch.WatchTrailLink
import app.openhikes.watch.WatchWalkReceiver
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Binds *Send to watch* to the phone's half of the watch link, and hands the hikes recorded on the
 * watch to [WatchWalkReceiver].
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchModule {
    @Binds
    fun bindWatchTrailSender(impl: WatchTrailLink): WatchTrailSender

    @Binds
    @IntoSet
    fun bindWatchWalkReceiver(impl: WatchWalkReceiver): WearableLinkReceiver
}
