package app.openhikes

import android.app.Application
import android.content.res.Configuration as ResourcesConfiguration
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.openhikes.core.location.BackgroundTrailTracker
import app.openhikes.core.location.JunctionVoice
import app.openhikes.core.location.NotificationChannelLocalizer
import app.openhikes.core.map.MapRuntimeConfigurator
import app.openhikes.watch.WatchRecordingMirror
import app.openhikes.watch.WatchTrailLink
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point bootstrapping Hilt dependency injection, MapLibre request hooks,
 * Hilt-backed WorkManager, the paired watch's recording mirror, and *Background Trail Tracking*,
 * which a process started by a background location delivery or a reboot needs running first.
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
    lateinit var notificationChannelLocalizer: NotificationChannelLocalizer

    @Inject
    lateinit var junctionVoice: JunctionVoice

    @Inject
    lateinit var backgroundTrailTracker: BackgroundTrailTracker

    override fun onCreate() {
        super.onCreate()
        mapRuntimeConfigurator.ensureConfigured()
        trailWidgetSnapshotCoordinator.start()
        watchRecordingMirror.start()
        watchTrailLink.start()
        backgroundTrailTracker.start()
    }

    /**
     * A language picked for OpenHikes alone, or for the whole system, while the app runs: the
     * channels Android lists in its settings take the new language's names, and spoken junction
     * guidance switches voice and phrasing to match. See [LocaleChangedReceiver] for a change
     * made while the app was not running.
     */
    override fun onConfigurationChanged(newConfig: ResourcesConfiguration) {
        super.onConfigurationChanged(newConfig)
        notificationChannelLocalizer.refreshExistingChannels()
        junctionVoice.onLocaleChanged()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
