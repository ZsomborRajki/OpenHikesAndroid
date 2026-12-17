package app.openhikes.wear.di

import android.os.SystemClock
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.SystemOpenHikesClock
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.wear.link.PhoneLinkReceiver
import app.openhikes.wear.surfaces.NotificationOngoingRecordingSurface
import app.openhikes.wear.surfaces.OngoingRecordingSurface
import app.openhikes.wear.surfaces.TileRefresher
import app.openhikes.wear.tile.SystemTileRefresher
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The watch app's composition root: dispatchers, its process scope, and its clock.
 */
@Module
@InstallIn(SingletonComponent::class)
object WatchAppModule {
    @Provides
    @Singleton
    @DefaultDispatcher
    @Suppress("InjectDispatcher")
    fun provideDefaultDispatcher(): CoroutineDispatcher = Dispatchers.Default

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(@DefaultDispatcher defaultDispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + defaultDispatcher)

    /**
     * Monotonic time is [SystemClock.elapsedRealtime], the base the ongoing activity's stopwatch
     * counts in, so a reading's arrival anchors both the app's clock and the watch face's.
     */
    @Provides
    @Singleton
    fun provideClock(): OpenHikesClock = SystemOpenHikesClock { SystemClock.elapsedRealtime() }
}

/**
 * Binds the platform surfaces outside the watch app, and the receiver of the phone's messages.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchSurfacesModule {
    @Binds
    @Singleton
    fun bindOngoingRecordingSurface(impl: NotificationOngoingRecordingSurface): OngoingRecordingSurface

    @Binds
    fun bindTileRefresher(impl: SystemTileRefresher): TileRefresher

    @Binds
    @IntoSet
    fun bindPhoneLinkReceiver(impl: PhoneLinkReceiver): WearableLinkReceiver
}
