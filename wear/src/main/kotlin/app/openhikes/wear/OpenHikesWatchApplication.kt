package app.openhikes.wear

import android.app.Application
import app.openhikes.wear.surfaces.WatchSurfacesSync
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * The Wear OS companion. In this slice it mirrors and drives the hike the phone records; it keeps
 * no hikes, account, or network access of its own.
 */
@HiltAndroidApp
class OpenHikesWatchApplication : Application() {
    @Inject
    lateinit var surfacesSync: WatchSurfacesSync

    override fun onCreate() {
        super.onCreate()
        surfacesSync.start()
    }
}
