package app.openhikes.core.data.di

import android.content.Context
import app.openhikes.core.common.sync.DriveConnectionStore
import app.openhikes.core.common.sync.DriveHikeCodec
import app.openhikes.core.data.AndroidHikeTitleWords
import app.openhikes.core.data.DefaultDriveSync
import app.openhikes.core.data.DriveLibraryEffects
import app.openhikes.core.data.DriveReconciler
import app.openhikes.core.data.DriveSync
import app.openhikes.core.data.PhoneDriveLibraryEffects
import app.openhikes.core.data.RoomDriveReconciler
import app.openhikes.core.datastore.ProtoDriveConnectionStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class DriveSyncModule {
    @Binds
    internal abstract fun bindSync(sync: DefaultDriveSync): DriveSync

    @Binds
    internal abstract fun bindStore(store: ProtoDriveConnectionStore): DriveConnectionStore

    @Binds
    internal abstract fun bindReconciler(reconciler: RoomDriveReconciler): DriveReconciler

    @Binds
    internal abstract fun bindEffects(effects: PhoneDriveLibraryEffects): DriveLibraryEffects

    companion object {
        @Provides
        fun codec(@ApplicationContext context: Context) = DriveHikeCodec(AndroidHikeTitleWords(context))
    }
}
