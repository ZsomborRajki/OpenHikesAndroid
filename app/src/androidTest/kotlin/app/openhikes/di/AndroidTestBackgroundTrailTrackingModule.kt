package app.openhikes.di

import app.openhikes.core.location.TrailArrivalNotifier
import app.openhikes.core.location.di.BackgroundTrailTrackingHardwareModule
import app.openhikes.core.model.BackgroundAllowancesSource
import app.openhikes.core.model.BackgroundLocationAccessSource
import app.openhikes.core.model.TrailArrivalWatch
import app.openhikes.core.testing.FakeBackgroundAllowancesSource
import app.openhikes.core.testing.FakeBackgroundLocationAccessSource
import app.openhikes.core.testing.FakeTrailArrivalWatch
import app.openhikes.core.testing.android.FakeTrailArrivalNotifier
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Keeps Background Trail Tracking off the phone's location and notifications: its grant, its
 * background location request, and the arrival it falls back to announcing are all fakes.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [BackgroundTrailTrackingHardwareModule::class]
)
object AndroidTestBackgroundTrailTrackingModule {
    @Provides
    @Singleton
    fun provideFakeTrailArrivalWatch(): FakeTrailArrivalWatch = FakeTrailArrivalWatch()

    @Provides
    @Singleton
    fun provideTrailArrivalWatch(fake: FakeTrailArrivalWatch): TrailArrivalWatch = fake

    @Provides
    @Singleton
    fun provideFakeBackgroundLocationAccessSource(): FakeBackgroundLocationAccessSource =
        FakeBackgroundLocationAccessSource()

    @Provides
    @Singleton
    fun provideBackgroundLocationAccessSource(
        fake: FakeBackgroundLocationAccessSource
    ): BackgroundLocationAccessSource = fake

    @Provides
    @Singleton
    fun provideFakeBackgroundAllowancesSource(): FakeBackgroundAllowancesSource = FakeBackgroundAllowancesSource()

    @Provides
    @Singleton
    fun provideBackgroundAllowancesSource(fake: FakeBackgroundAllowancesSource): BackgroundAllowancesSource = fake

    @Provides
    @Singleton
    fun provideFakeTrailArrivalNotifier(): FakeTrailArrivalNotifier = FakeTrailArrivalNotifier()

    @Provides
    @Singleton
    fun provideTrailArrivalNotifier(fake: FakeTrailArrivalNotifier): TrailArrivalNotifier = fake
}
