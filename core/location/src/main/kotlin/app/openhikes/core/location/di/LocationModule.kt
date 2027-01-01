package app.openhikes.core.location.di

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.RecordingTitleWords
import app.openhikes.core.common.elevation.GeoidModel
import app.openhikes.core.common.elevation.SeaLevelHeights
import app.openhikes.core.common.motion.MotionSensorAccess
import app.openhikes.core.common.motion.SignificantMotionSensor
import app.openhikes.core.common.motion.StepCountSensor
import app.openhikes.core.data.RecordingDraftPlacesJournal
import app.openhikes.core.location.AndroidArrivalGiveUpAlarm
import app.openhikes.core.location.AndroidAutoPauseReminderAlarm
import app.openhikes.core.location.AndroidBarometerFeed
import app.openhikes.core.location.AndroidDevicePowerMonitor
import app.openhikes.core.location.AndroidEndedProcesses
import app.openhikes.core.location.AndroidGeoidModel
import app.openhikes.core.location.AndroidHikeReminderNotifier
import app.openhikes.core.location.AndroidHikerPositionFeed
import app.openhikes.core.location.AndroidInterruptedHikeNotifier
import app.openhikes.core.location.AndroidJunctionVoice
import app.openhikes.core.location.AndroidLocationFeed
import app.openhikes.core.location.AndroidMotionSensorAccess
import app.openhikes.core.location.AndroidNotificationPoster
import app.openhikes.core.location.AndroidRecordingServiceBridge
import app.openhikes.core.location.AndroidRecordingTitleWords
import app.openhikes.core.location.AndroidSignificantMotionSensor
import app.openhikes.core.location.AndroidStepCountSensor
import app.openhikes.core.location.ArrivalGiveUpAlarm
import app.openhikes.core.location.AutoPauseReminderAlarm
import app.openhikes.core.location.BarometerFeed
import app.openhikes.core.location.DefaultHikeReminderController
import app.openhikes.core.location.DefaultRecordingController
import app.openhikes.core.location.DefaultTrailJunctionProvider
import app.openhikes.core.location.DefaultTrailWalkController
import app.openhikes.core.location.DevicePowerMonitor
import app.openhikes.core.location.EndedProcesses
import app.openhikes.core.location.HikeReminderController
import app.openhikes.core.location.HikeReminderNotifier
import app.openhikes.core.location.HikerPositionFeed
import app.openhikes.core.location.InterruptedHikeNotice
import app.openhikes.core.location.InterruptedHikeNotifier
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.location.LocationFeed
import app.openhikes.core.location.MinuteTicks
import app.openhikes.core.location.MotionFeed
import app.openhikes.core.location.NotificationPoster
import app.openhikes.core.location.RecordingController
import app.openhikes.core.location.RecordingDistanceEvidenceSource
import app.openhikes.core.location.RecordingScreenSeen
import app.openhikes.core.location.RecordingServiceBridge
import app.openhikes.core.location.SensorMotionFeed
import app.openhikes.core.location.StepCounterDistanceEvidenceSource
import app.openhikes.core.location.SystemMinuteTicks
import app.openhikes.core.location.TrackJournal
import app.openhikes.core.location.TrailJunctionProvider
import app.openhikes.core.location.TrailWalkController
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class RecordingJournalDir

/**
 * Software/repository bindings for the recording engine and track journal.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocationBindingsModule {
    @Binds
    @Singleton
    internal abstract fun bindRecordingController(impl: DefaultRecordingController): RecordingController

    @Binds
    @Singleton
    internal abstract fun bindTrailWalkController(impl: DefaultTrailWalkController): TrailWalkController

    @Binds
    @Singleton
    internal abstract fun bindTrailJunctionProvider(impl: DefaultTrailJunctionProvider): TrailJunctionProvider

    @Binds
    @Singleton
    internal abstract fun bindHikeReminderController(impl: DefaultHikeReminderController): HikeReminderController

    @Binds
    internal abstract fun bindInterruptedHikeNotifier(impl: AndroidInterruptedHikeNotifier): InterruptedHikeNotifier

    @Binds
    abstract fun bindRecordingScreenSeen(impl: InterruptedHikeNotice): RecordingScreenSeen

    @Binds
    @Singleton
    abstract fun bindRecordingTitleWords(impl: AndroidRecordingTitleWords): RecordingTitleWords

    /** Software over the step counter, which test graphs replace with a fake counter, never this. */
    @Binds
    @Singleton
    internal abstract fun bindDistanceEvidence(impl: StepCounterDistanceEvidenceSource): RecordingDistanceEvidenceSource

    /** Data that Android ships with itself, the same in every run, so test graphs keep it. */
    @Binds
    internal abstract fun bindGeoidModel(impl: AndroidGeoidModel): GeoidModel

    companion object {
        @Provides
        fun provideRecordingDraftPlacesJournal(journal: TrackJournal): RecordingDraftPlacesJournal = journal

        @Provides
        @Singleton
        fun provideHikeClock(clock: OpenHikesClock): HikeClock = HikeClock(clock)

        @Provides
        @Singleton
        fun provideTrackJournal(
            @RecordingJournalDir journalDir: File,
            clock: HikeClock,
            heights: SeaLevelHeights,
            @IoDispatcher ioDispatcher: CoroutineDispatcher,
            @ApplicationScope applicationScope: CoroutineScope
        ): TrackJournal = TrackJournal(
            directory = journalDir,
            clock = clock,
            ioDispatcher = ioDispatcher,
            flushScope = applicationScope,
            heightOfEarlierVersion = heights::ofEarlierVersion
        )
    }
}

/**
 * Hardware/OS bindings replaced by deterministic fakes in JVM and instrumented test modules.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocationHardwareModule {
    @Binds
    @Singleton
    internal abstract fun bindLocationFeed(impl: AndroidLocationFeed): LocationFeed

    @Binds
    @Singleton
    internal abstract fun bindHikerPositionFeed(impl: AndroidHikerPositionFeed): HikerPositionFeed

    @Binds
    @Singleton
    internal abstract fun bindMotionFeed(impl: SensorMotionFeed): MotionFeed

    @Binds
    @Singleton
    internal abstract fun bindBarometerFeed(impl: AndroidBarometerFeed): BarometerFeed

    @Binds
    @Singleton
    internal abstract fun bindStepCountSensor(impl: AndroidStepCountSensor): StepCountSensor

    @Binds
    @Singleton
    internal abstract fun bindSignificantMotionSensor(impl: AndroidSignificantMotionSensor): SignificantMotionSensor

    @Binds
    @Singleton
    internal abstract fun bindMotionSensorAccess(impl: AndroidMotionSensorAccess): MotionSensorAccess

    @Binds
    @Singleton
    internal abstract fun bindDevicePowerMonitor(impl: AndroidDevicePowerMonitor): DevicePowerMonitor

    @Binds
    @Singleton
    internal abstract fun bindRecordingServiceBridge(impl: AndroidRecordingServiceBridge): RecordingServiceBridge

    @Binds
    @Singleton
    internal abstract fun bindNotificationPoster(impl: AndroidNotificationPoster): NotificationPoster

    @Binds
    @Singleton
    internal abstract fun bindJunctionVoice(impl: AndroidJunctionVoice): JunctionVoice

    @Binds
    @Singleton
    internal abstract fun bindHikeReminderNotifier(impl: AndroidHikeReminderNotifier): HikeReminderNotifier

    @Binds
    internal abstract fun bindMinuteTicks(impl: SystemMinuteTicks): MinuteTicks

    companion object {
        private const val JOURNAL_DIR_NAME = "recording"

        @Provides
        @Singleton
        @RecordingJournalDir
        fun provideRecordingJournalDir(@ApplicationContext context: Context): File =
            File(context.noBackupFilesDir, JOURNAL_DIR_NAME)
    }
}

/**
 * What Android keeps for the app past the end of a process: the alarms it set, and how it ended. Replaced
 * in the same test modules as [LocationHardwareModule], so that no test sets an alarm of the phone's.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LocationAlarmModule {
    @Binds
    internal abstract fun bindArrivalGiveUpAlarm(impl: AndroidArrivalGiveUpAlarm): ArrivalGiveUpAlarm

    @Binds
    internal abstract fun bindAutoPauseReminderAlarm(impl: AndroidAutoPauseReminderAlarm): AutoPauseReminderAlarm

    @Binds
    internal abstract fun bindEndedProcesses(impl: AndroidEndedProcesses): EndedProcesses
}
