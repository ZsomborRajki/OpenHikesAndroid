package app.openhikes.wear

import android.app.Application
import app.openhikes.core.common.watch.WatchWalkSender
import app.openhikes.wear.record.WatchRecorder
import app.openhikes.wear.surfaces.WatchSurfacesSync
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * The Wear OS companion: it mirrors and drives the hike the phone records, follows trails sent from
 * the phone, and records a hike on its own, which it keeps only until the phone has stored it. No
 * account and no network access of its own.
 */
@HiltAndroidApp
class OpenHikesWatchApplication : Application() {
    @Inject
    lateinit var surfacesSync: WatchSurfacesSync

    @Inject
    lateinit var recorder: WatchRecorder

    @Inject
    lateinit var walkSender: WatchWalkSender

    override fun onCreate() {
        super.onCreate()
        surfacesSync.start()
        // A journal left by a process that died mid-walk is read now, so every surface shows the
        // interrupted walk; the walks kept for the phone are offered if it is in reach.
        recorder.load()
        walkSender.send()
    }
}
