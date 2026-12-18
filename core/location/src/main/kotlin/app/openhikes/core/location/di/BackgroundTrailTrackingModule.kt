package app.openhikes.core.location.di

import app.openhikes.core.location.AndroidBackgroundAllowancesSource
import app.openhikes.core.location.AndroidBackgroundLocationAccessSource
import app.openhikes.core.location.AndroidTrailArrivalNotifier
import app.openhikes.core.location.AndroidTrailArrivalWatch
import app.openhikes.core.location.BackgroundTrailTracker
import app.openhikes.core.location.BackgroundTrailTracking
import app.openhikes.core.location.TrailArrivalNotifier
import app.openhikes.core.model.BackgroundAllowancesSource
import app.openhikes.core.model.BackgroundLocationAccessSource
import app.openhikes.core.model.TrailArrivalWatch
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** *Background Trail Tracking* as Settings and the rest of the app see it. */
@Module
@InstallIn(SingletonComponent::class)
abstract class BackgroundTrailTrackingModule {
    @Binds
    internal abstract fun bindBackgroundTrailTracking(impl: BackgroundTrailTracker): BackgroundTrailTracking
}

/**
 * The phone's side of *Background Trail Tracking*: its location grants, what else Android allows
 * (notifications, battery use), the background location request, and the notification an arrival
 * falls back to. Replaced by fakes in test modules so no
 * test asks Android for location or posts a notification.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class BackgroundTrailTrackingHardwareModule {
    @Binds
    @Singleton
    internal abstract fun bindTrailArrivalWatch(impl: AndroidTrailArrivalWatch): TrailArrivalWatch

    @Binds
    internal abstract fun bindBackgroundLocationAccessSource(
        impl: AndroidBackgroundLocationAccessSource
    ): BackgroundLocationAccessSource

    @Binds
    internal abstract fun bindBackgroundAllowancesSource(
        impl: AndroidBackgroundAllowancesSource
    ): BackgroundAllowancesSource

    @Binds
    internal abstract fun bindTrailArrivalNotifier(impl: AndroidTrailArrivalNotifier): TrailArrivalNotifier
}
