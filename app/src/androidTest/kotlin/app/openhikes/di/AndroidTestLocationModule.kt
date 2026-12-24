package app.openhikes.di

import android.content.Context
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.location.ArrivalGiveUpAlarm
import app.openhikes.core.location.AutoPauseReminderAlarm
import app.openhikes.core.location.BarometerFeed
import app.openhikes.core.location.DevicePowerMonitor
import app.openhikes.core.location.EndedProcesses
import app.openhikes.core.location.HikeReminderNotifier
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.MinuteTicks
import app.openhikes.core.location.MotionFeed
import app.openhikes.core.location.NotificationPoster
import app.openhikes.core.location.RecordingServiceBridge
import app.openhikes.core.location.di.LocationAlarmModule
import app.openhikes.core.location.di.LocationHardwareModule
import app.openhikes.core.location.di.RecordingJournalDir
import app.openhikes.core.testing.FakeMotionSensorAccess
import app.openhikes.core.testing.FakeStepCountSensor
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeAutoPauseReminderAlarm
import app.openhikes.core.testing.android.FakeBarometerFeed
import app.openhikes.core.testing.android.FakeDevicePowerMonitor
import app.openhikes.core.testing.android.FakeEndedProcesses
import app.openhikes.core.testing.android.FakeHikeReminderNotifier
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeJunctionVoice
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeMinuteTicks
import app.openhikes.core.testing.android.FakeMotionFeed
import app.openhikes.core.testing.android.FakeNotificationPoster
import app.openhikes.core.testing.android.FakeRecordingServiceBridge
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.io.File
import javax.inject.Singleton

/**
 * Replaces location hardware feeds with deterministic fakes in instrumented accessibility tests.
 */
@Module
@TestInstallIn(
    components = [SingletonComponent::class],
    replaces = [LocationHardwareModule::class, LocationAlarmModule::class]
)
interface AndroidTestLocationModule {
    @Binds
    @Singleton
    fun bindLocationFeed(impl: FakeLocationFeed): LocationFeed

    @Binds
    fun bindAutoPauseReminderAlarm(impl: FakeAutoPauseReminderAlarm): AutoPauseReminderAlarm

    @Binds
    fun bindEndedProcesses(impl: FakeEndedProcesses): EndedProcesses

    @Binds
    fun bindMinuteTicks(impl: FakeMinuteTicks): MinuteTicks

    @Binds
    @Singleton
    fun bindHikerPositionFeed(impl: FakeHikerPositionFeed): HikerPositionFeed

    @Binds
    @Singleton
    fun bindMotionFeed(impl: FakeMotionFeed): MotionFeed

    @Binds
    @Singleton
    fun bindBarometerFeed(impl: FakeBarometerFeed): BarometerFeed

    @Binds
    @Singleton
    fun bindDevicePowerMonitor(impl: FakeDevicePowerMonitor): DevicePowerMonitor

    @Binds
    @Singleton
    fun bindServiceBridge(impl: FakeRecordingServiceBridge): RecordingServiceBridge

    @Binds
    @Singleton
    fun bindNotificationPoster(impl: FakeNotificationPoster): NotificationPoster

    @Binds
    @Singleton
    fun bindJunctionVoice(impl: FakeJunctionVoice): JunctionVoice

    @Binds
    @Singleton
    fun bindHikeReminderNotifier(impl: FakeHikeReminderNotifier): HikeReminderNotifier

    companion object {
        @Provides
        fun provideArrivalGiveUpAlarm(): ArrivalGiveUpAlarm = ArrivalGiveUpAlarm.None

        /** Allowed already, so no journey meets the system prompt; the feeds are fakes either way. */
        @Provides
        @Singleton
        fun provideMotionSensorAccess(): MotionSensorAccess = FakeMotionSensorAccess(granted = true)

        /**
         * The step counter, a fake every journey shares: the real distance evidence reads it, so
         * a journey that agrees to path evidence and emits steps exercises Stop end to end.
         */
        @Provides
        @Singleton
        fun provideFakeStepCountSensor(clock: TestClock): FakeStepCountSensor = FakeStepCountSensor(clock)

        @Provides
        @Singleton
        fun provideStepCountSensor(sensor: FakeStepCountSensor): StepCountSensor = sensor

        @Provides
        @Singleton
        @RecordingJournalDir
        fun provideJournalDir(@ApplicationContext context: Context): File =
            File(context.cacheDir, "android-test-recording-journal")
    }
}
