package app.openhikes

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.openhikes.core.map.MapRuntimeConfigurator
import app.openhikes.widget.TrailWidgetSnapshotCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Application entry point bootstrapping Hilt dependency injection, MapLibre request hooks,
 * and Hilt-backed WorkManager.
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

    override fun onCreate() {
        super.onCreate()
        mapRuntimeConfigurator.ensureConfigured()
        trailWidgetSnapshotCoordinator.start()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
