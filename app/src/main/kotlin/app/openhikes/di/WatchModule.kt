package app.openhikes.di

import app.openhikes.core.common.watch.WatchTrailStampStore
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.core.data.WatchTrailSender
import app.openhikes.core.datastore.ProtoWatchTrailStampStore
import app.openhikes.watch.WatchTrailLink
import app.openhikes.watch.WatchTrailMapQueue
import app.openhikes.watch.WatchTrailMapReceiver
import app.openhikes.watch.WatchWalkReceiver
import app.openhikes.watch.WorkManagerWatchTrailMapQueue
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * Binds *Send to watch* to the phone's half of the watch link, and hands the hikes recorded on the
 * watch to [WatchWalkReceiver] and its asks for map pictures to [WatchTrailMapReceiver].
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchModule {
    @Binds
    fun bindWatchTrailSender(impl: WatchTrailLink): WatchTrailSender

    @Binds
    fun bindWatchTrailStampStore(impl: ProtoWatchTrailStampStore): WatchTrailStampStore

    @Binds
    @IntoSet
    fun bindWatchWalkReceiver(impl: WatchWalkReceiver): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindWatchTrailMapReceiver(impl: WatchTrailMapReceiver): WearableLinkReceiver

    @Binds
    fun bindWatchTrailMapQueue(impl: WorkManagerWatchTrailMapQueue): WatchTrailMapQueue
}
