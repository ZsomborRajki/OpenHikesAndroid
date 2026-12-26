package app.openhikes.di

import android.app.PendingIntent
import android.content.Intent
import app.openhikes.core.common.sync.DriveAuthorization
import app.openhikes.core.common.sync.DriveFiles
import app.openhikes.core.data.DriveWalks
import app.openhikes.core.location.TrailWalkController
import app.openhikes.core.network.HttpDriveFiles
import app.openhikes.core.wearable.PlayDriveAuthorization
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Only the phone opts into the Drive bridge. No Google API type crosses the module boundary. */
@Module
@InstallIn(SingletonComponent::class)
interface DriveModule {
    @Binds
    fun authorization(client: PlayDriveAuthorization): DriveAuthorization<PendingIntent, Intent>

    @Binds
    fun files(client: HttpDriveFiles): DriveFiles

    companion object {
        @Provides
        fun driveWalks(controller: TrailWalkController) = DriveWalks(
            isActive = { id ->
                val current = controller.sessionState.value
                current.walkedHikeId == id || current.arrivingTrail?.hikeId == id
            },
            onDeleted = controller::onHikeDeleted,
            onRerouted = controller::onHikeRouteChanged,
            commitFollow = controller::commitSyncedFollow
        )
    }
}
