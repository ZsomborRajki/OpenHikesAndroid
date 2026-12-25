package app.openhikes.core.database.di

import android.content.Context
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.database.MigrationPolicy
import app.openhikes.core.database.OpenHikesDatabase
import app.openhikes.core.database.OpenHikesDatabases
import app.openhikes.core.database.OpenHikesLocalDatabase
import app.openhikes.core.database.dao.HealthConnectExportDao
import app.openhikes.core.database.dao.HikeDao
import app.openhikes.core.database.dao.HikeLinkDao
import app.openhikes.core.database.dao.HikeLocalStateDao
import app.openhikes.core.database.dao.HikePhotoDao
import app.openhikes.core.database.dao.HikeWalkDao
import app.openhikes.core.database.dao.TrailDraftDao
import app.openhikes.core.database.dao.TrailPointDao
import app.openhikes.core.database.dao.TrailStopRecentDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher

/**
 * Hilt bindings for the portable and device-local Room databases, which are built and opened
 * together, and for the [LibraryStorage] that says whether they opened on disk.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideOpenHikesDatabases(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): OpenHikesDatabases = if (launchConfigHolder.current.value.useInMemoryDatabase) {
        OpenHikesDatabases.inMemory(context)
    } else {
        OpenHikesDatabases.onDisk(context, MigrationPolicy.forThisBuild, ioDispatcher)
    }

    @Provides
    fun provideOpenHikesDatabase(databases: OpenHikesDatabases): OpenHikesDatabase = databases.portable

    @Provides
    fun provideOpenHikesLocalDatabase(databases: OpenHikesDatabases): OpenHikesLocalDatabase = databases.local

    @Provides
    fun provideLibraryStorage(databases: OpenHikesDatabases): LibraryStorage = databases.storage
}

/** Hilt bindings for the DAOs of the two library databases. */
@Module
@InstallIn(SingletonComponent::class)
object DaoModule {
    @Provides
    fun provideHikeDao(database: OpenHikesDatabase): HikeDao = database.hikeDao()

    @Provides
    fun provideTrailPointDao(database: OpenHikesDatabase): TrailPointDao = database.trailPointDao()

    @Provides
    fun provideHikeWalkDao(database: OpenHikesDatabase): HikeWalkDao = database.hikeWalkDao()

    @Provides
    fun provideHikePhotoDao(database: OpenHikesDatabase): HikePhotoDao = database.hikePhotoDao()

    @Provides
    fun provideHikeLocalStateDao(database: OpenHikesLocalDatabase): HikeLocalStateDao = database.hikeLocalStateDao()

    @Provides
    fun provideTrailDraftDao(database: OpenHikesLocalDatabase): TrailDraftDao = database.trailDraftDao()

    @Provides
    fun provideHealthConnectExportDao(database: OpenHikesLocalDatabase): HealthConnectExportDao =
        database.healthConnectExportDao()

    @Provides
    fun provideHikeLinkDao(database: OpenHikesLocalDatabase): HikeLinkDao = database.hikeLinkDao()

    @Provides
    fun provideTrailStopRecentDao(database: OpenHikesLocalDatabase): TrailStopRecentDao = database.trailStopRecentDao()
}
