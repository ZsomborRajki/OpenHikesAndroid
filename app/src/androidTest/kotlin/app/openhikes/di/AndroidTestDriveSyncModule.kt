package app.openhikes.di

import app.openhikes.core.data.DriveSync
import app.openhikes.core.data.di.DriveSyncModule
import app.openhikes.core.testing.android.FakeDriveSync
import dagger.Binds
import dagger.Module
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn

/** Journeys can exercise Backup and foreground launches without Play services or a Drive account. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [DriveSyncModule::class])
interface AndroidTestDriveSyncModule {
    @Binds
    fun bindDriveSync(sync: FakeDriveSync): DriveSync
}
