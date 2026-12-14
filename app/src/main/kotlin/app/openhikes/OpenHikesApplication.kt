package app.openhikes

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.openhikes.core.map.MapRuntimeConfigurator
import app.openhikes.watch.WatchRecordingMirror
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point bootstrapping Hilt dependency injection, MapLibre request hooks,
 * Hilt-backed WorkManager, and the paired watch's recording mirror.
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

    override fun onCreate() {
        super.onCreate()
        mapRuntimeConfigurator.ensureConfigured()
        trailWidgetSnapshotCoordinator.start()
        watchRecordingMirror.start()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
