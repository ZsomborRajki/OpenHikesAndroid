package app.openhikes

import android.app.Application
import android.content.res.Configuration as ResourcesConfiguration
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.openhikes.core.datastore.RetiredDataStoreFiles
import app.openhikes.core.location.BackgroundTrailTracker
import app.openhikes.core.location.HikeWeatherSync
import app.openhikes.core.location.InterruptedHikeNotice
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.location.NotificationChannelLocalizer
import app.openhikes.core.map.MapRuntimeConfigurator
import app.openhikes.watch.WatchRecordingMirror
import app.openhikes.watch.WatchSettingsLink
import app.openhikes.watch.WatchTrailLink
import app.openhikes.watch.WatchWalkReceiver
import app.openhikes.widget.TrailStatsWidgetPreviews
import app.openhikes.widget.TrailWidgetLostRedraws
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point bootstrapping Hilt dependency injection, MapLibre request hooks,
 * Hilt-backed WorkManager, which a phone with no storage left refuses without ending the app
 * ([keepRunningOnFullStorage]), the paired watch's recording mirror, the hikes recorded on the watch,
 * *Background Trail Tracking*, which a process started by a background location delivery or a
 * reboot needs running first, the weather's view of the hike under way, which outlives the screens
 * ([HikeWeatherSync]), the notice of a hike that stopped by itself ([InterruptedHikeNotice]), the
 * drawing of widgets whose queued redraw was lost ([TrailWidgetLostRedraws]), and the deletion of
 * stores earlier versions left behind ([RetiredDataStoreFiles]). The watch's hikes wait
 * in their own coroutine for the library to say whether it opened
 * ([app.openhikes.core.common.storage.LibraryStorage]), so the order of these starts does not
 * matter.
 */
@HiltAndroidApp
class OpenHikesApplication :
    Application(),
    Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var mapRuntimeConfigurator: MapRuntimeConfigurator

    @Inject
    lateinit var trailWidgetSnapshotCoordinator: TrailWidgetSnapshotCoordinator

    @Inject
    lateinit var watchRecordingMirror: WatchRecordingMirror

    @Inject
    lateinit var watchTrailLink: WatchTrailLink

    @Inject
    lateinit var watchWalkReceiver: WatchWalkReceiver

    @Inject
    lateinit var watchSettingsLink: WatchSettingsLink

    @Inject
    lateinit var notificationChannelLocalizer: NotificationChannelLocalizer

    @Inject
    lateinit var junctionVoice: JunctionVoice

    @Inject
    lateinit var backgroundTrailTracker: BackgroundTrailTracker

    @Inject
    lateinit var hikeWeatherSync: HikeWeatherSync

    @Inject
    lateinit var interruptedHikeNotice: InterruptedHikeNotice

    @Inject
    lateinit var trailStatsWidgetPreviews: TrailStatsWidgetPreviews

    @Inject
    lateinit var trailWidgetLostRedraws: TrailWidgetLostRedraws

    @Inject
    lateinit var retiredDataStoreFiles: RetiredDataStoreFiles

    override fun onCreate() {
        super.onCreate()
        mapRuntimeConfigurator.ensureConfigured()
        trailWidgetSnapshotCoordinator.start()
        trailWidgetSnapshotCoordinator.onFontScale(resources.configuration.fontScale)
        watchRecordingMirror.start()
        watchTrailLink.start()
        watchWalkReceiver.start()
        watchSettingsLink.start()
        backgroundTrailTracker.start()
        hikeWeatherSync.start()
        interruptedHikeNotice.start()
        trailStatsWidgetPreviews.start()
        trailWidgetLostRedraws.start()
        retiredDataStoreFiles.start()
    }

    /**
     * A language picked for OpenHikes alone, or for the whole system, while the app runs: the
     * channels Android lists in its settings take the new language's names, and spoken junction
     * guidance switches voice and phrasing to match, and the Trail Stats widget's picture in the
     * widget picker is drawn again in it. A new text size draws the placed trail widgets again.
     * See [LocaleChangedReceiver] for a change made while the app was not running.
     */
    override fun onConfigurationChanged(newConfig: ResourcesConfiguration) {
        super.onConfigurationChanged(newConfig)
        notificationChannelLocalizer.refreshExistingChannels()
        junctionVoice.onLocaleChanged()
        trailStatsWidgetPreviews.onConfigurationChanged()
        trailWidgetSnapshotCoordinator.onFontScale(newConfig.fontScale)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .keepRunningOnFullStorage()
            .build()
}
