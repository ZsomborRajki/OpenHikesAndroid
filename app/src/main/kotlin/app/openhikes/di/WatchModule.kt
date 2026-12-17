package app.openhikes.di

import app.openhikes.core.data.WatchTrailSender
import app.openhikes.watch.WatchTrailLink
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Binds *Send to watch* to the phone's half of the watch link.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchModule {
    @Binds
    fun bindWatchTrailSender(impl: WatchTrailLink): WatchTrailSender
}
