package app.openhikes.wear

import android.app.Application
import androidx.work.Configuration
import app.openhikes.wear.complication.WatchComplicationSync
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.surfaces.WatchSurfacesSync
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * The Wear OS companion: it mirrors and drives the hike the phone records, follows trails sent from
 * the phone, and records a hike on its own, which it keeps only until the phone has stored it. No
 * account and no network access of its own.
 *
 * WorkManager, which runs the background retry of a walk the phone has not stored
 * ([app.openhikes.core.model.WatchWalkBackgroundRetry]), starts on demand from here rather than at
 * every start of the process: the tile and the phone's pushes start it far more often than a walk
 * waits. A watch with no storage left refuses it, and stays open ([keepRunningOnFullStorage]).
 */
@HiltAndroidApp
class OpenHikesWatchApplication :
    Application(),
    Configuration.Provider {
    @Inject
    lateinit var surfacesSync: WatchSurfacesSync

    @Inject
    lateinit var complicationSync: WatchComplicationSync

    @Inject
    lateinit var recorder: WatchRecorder

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().keepRunningOnFullStorage().build()

    override fun onCreate() {
        super.onCreate()
        surfacesSync.start()
        complicationSync.start()
        // A journal left by a process that died mid-walk is read now, so every surface shows the
        // interrupted walk. The process starting is not a reason to send the walks kept for the
        // phone: the app on screen, the phone asking or coming back in reach, and the background
        // retry start those rounds (OpenHikesWatchApplicationTest).
        recorder.load()
    }
}
