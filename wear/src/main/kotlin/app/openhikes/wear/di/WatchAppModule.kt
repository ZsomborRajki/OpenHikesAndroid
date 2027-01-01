package app.openhikes.wear.di

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import app.openhikes.core.common.AppVersionCode
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.MainDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.SystemOpenHikesClock
import app.openhikes.core.common.elevation.GeoidModel
import app.openhikes.core.common.watch.WatchWalkOutbox
import app.openhikes.core.common.watch.WatchWalkRecordingCheck
import app.openhikes.core.common.watch.WatchWalkRetryScheduler
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.core.common.watch.WearableLinkReceiver
import app.openhikes.wear.complication.AlarmElapsedTimer
import app.openhikes.wear.complication.ComplicationRefresher
import app.openhikes.wear.complication.ElapsedTimer
import app.openhikes.wear.complication.SystemComplicationRefresher
import app.openhikes.wear.follow.AndroidGeoidModel
import app.openhikes.wear.follow.FollowServiceStarter
import app.openhikes.wear.follow.PhoneJunctionWarningsSwitch
import app.openhikes.wear.follow.PlatformWatchLocationSource
import app.openhikes.wear.follow.SensorWatchCompass
import app.openhikes.wear.follow.SystemFollowServiceStarter
import app.openhikes.wear.follow.VibratorWristTapper
import app.openhikes.wear.follow.WatchCompass
import app.openhikes.wear.follow.WatchJunctionWarningsSwitch
import app.openhikes.wear.follow.WatchLocationSource
import app.openhikes.wear.follow.WristTapper
import app.openhikes.wear.link.PhoneLinkReceiver
import app.openhikes.wear.record.DiskWatchStorage
import app.openhikes.wear.record.FileWatchJournalStore
import app.openhikes.wear.record.FileWatchWalkOutbox
import app.openhikes.wear.record.PhoneAutoPauseSwitch
import app.openhikes.wear.record.PhoneDistanceUnitSource
import app.openhikes.wear.record.RecordingServiceStarter
import app.openhikes.wear.record.RecordingWristTapper
import app.openhikes.wear.record.SystemRecordingServiceStarter
import app.openhikes.wear.record.VibratorRecordingWristTapper
import app.openhikes.wear.record.WatchAndPhoneRecordingCheck
import app.openhikes.wear.record.WatchAutoPauseSwitch
import app.openhikes.wear.record.WatchDistanceUnitSource
import app.openhikes.wear.record.WatchJournalStore
import app.openhikes.wear.record.WatchStorage
import app.openhikes.wear.record.WatchWalkBackgroundRetrier
import app.openhikes.wear.record.WatchWalkRetryAttempt
import app.openhikes.wear.record.WorkManagerWatchWalkRetryScheduler
import app.openhikes.wear.surfaces.InterruptedHikeSurface
import app.openhikes.wear.surfaces.NotificationInterruptedHikeSurface
import app.openhikes.wear.surfaces.NotificationOngoingRecordingSurface
import app.openhikes.wear.surfaces.OngoingRecordingSurface
import app.openhikes.wear.surfaces.TileRefresher
import app.openhikes.wear.tile.SystemTileRefresher
import app.openhikes.wear.trail.FileWatchMapPictureStore
import app.openhikes.wear.trail.FileWatchTrailStore
import app.openhikes.wear.trail.TrailLinkReceiver
import app.openhikes.wear.trail.WatchMapPictureStore
import app.openhikes.wear.trail.WatchTrailStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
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
    @IoDispatcher
    @Suppress("InjectDispatcher")
    fun provideIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

    @Provides
    @Singleton
    @MainDispatcher
    @Suppress("InjectDispatcher")
    fun provideMainDispatcher(): CoroutineDispatcher = Dispatchers.Main

    @Provides
    @Singleton
    @ApplicationScope
    fun provideApplicationScope(@DefaultDispatcher defaultDispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(SupervisorJob() + defaultDispatcher)

    /** The watch app's version, which a rejection by the phone is remembered against. */
    @Provides
    @AppVersionCode
    fun provideAppVersion(@ApplicationContext context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    /**
     * Monotonic time is [SystemClock.elapsedRealtime], the base the ongoing activity's stopwatch
     * counts in, so a reading's arrival anchors both the app's clock and the watch face's.
     */
    @Provides
    @Singleton
    fun provideClock(@ApplicationContext context: Context): OpenHikesClock = SystemOpenHikesClock(
        monotonicMillisProvider = SystemClock::elapsedRealtime,
        bootCountProvider = { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0) }
    )

    @Provides
    @Singleton
    fun provideHikeClock(clock: OpenHikesClock): HikeClock = HikeClock(clock)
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
    fun bindInterruptedHikeSurface(impl: NotificationInterruptedHikeSurface): InterruptedHikeSurface

    @Binds
    fun bindTileRefresher(impl: SystemTileRefresher): TileRefresher

    @Binds
    fun bindComplicationRefresher(impl: SystemComplicationRefresher): ComplicationRefresher

    @Binds
    fun bindElapsedTimer(impl: AlarmElapsedTimer): ElapsedTimer

    @Binds
    @IntoSet
    fun bindPhoneLinkReceiver(impl: PhoneLinkReceiver): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindTrailLinkReceiver(impl: TrailLinkReceiver): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindWalkSender(impl: WatchWalkSender): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindAutoPauseSwitchReceiver(impl: PhoneAutoPauseSwitch): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindJunctionWarningsSwitchReceiver(impl: PhoneJunctionWarningsSwitch): WearableLinkReceiver

    @Binds
    @IntoSet
    fun bindDistanceUnitReceiver(impl: PhoneDistanceUnitSource): WearableLinkReceiver
}

/**
 * Following a trail on the watch: where its trails and their map pictures are kept, its location and
 * compass, the wrist taps and whether there are any, and the foreground service.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchFollowModule {
    @Binds
    fun bindTrailStore(impl: FileWatchTrailStore): WatchTrailStore

    @Binds
    fun bindMapPictureStore(impl: FileWatchMapPictureStore): WatchMapPictureStore

    @Binds
    fun bindCompass(impl: SensorWatchCompass): WatchCompass

    @Binds
    fun bindGeoidModel(impl: AndroidGeoidModel): GeoidModel

    @Binds
    fun bindLocationSource(impl: PlatformWatchLocationSource): WatchLocationSource

    @Binds
    fun bindWristTapper(impl: VibratorWristTapper): WristTapper

    @Binds
    fun bindJunctionWarningsSwitch(impl: PhoneJunctionWarningsSwitch): WatchJunctionWarningsSwitch

    @Binds
    fun bindFollowServiceStarter(impl: SystemFollowServiceStarter): FollowServiceStarter
}

/**
 * Recording a hike on the watch alone: its journal, the walks kept for the phone, their background
 * retry and the recording check their unasked sends wait on, the unit every figure is shown in,
 * whether it pauses by itself, the wrist taps that confirm it, and the foreground service.
 */
@Module
@InstallIn(SingletonComponent::class)
interface WatchRecordModule {
    @Binds
    fun bindJournalStore(impl: FileWatchJournalStore): WatchJournalStore

    @Binds
    fun bindStorage(impl: DiskWatchStorage): WatchStorage

    @Binds
    fun bindWalkOutbox(impl: FileWatchWalkOutbox): WatchWalkOutbox

    @Binds
    fun bindWalkRetryScheduler(impl: WorkManagerWatchWalkRetryScheduler): WatchWalkRetryScheduler

    @Binds
    fun bindWalkRetryAttempt(impl: WatchWalkBackgroundRetrier): WatchWalkRetryAttempt

    @Binds
    fun bindWalkRecordingCheck(impl: WatchAndPhoneRecordingCheck): WatchWalkRecordingCheck

    @Binds
    fun bindDistanceUnitSource(impl: PhoneDistanceUnitSource): WatchDistanceUnitSource

    @Binds
    fun bindAutoPauseSwitch(impl: PhoneAutoPauseSwitch): WatchAutoPauseSwitch

    @Binds
    fun bindRecordingServiceStarter(impl: SystemRecordingServiceStarter): RecordingServiceStarter

    @Binds
    fun bindRecordingWristTapper(impl: VibratorRecordingWristTapper): RecordingWristTapper
}
