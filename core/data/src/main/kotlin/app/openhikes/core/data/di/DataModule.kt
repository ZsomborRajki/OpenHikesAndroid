package app.openhikes.core.data.di

import android.content.Context
import app.openhikes.core.common.ApplicationScope
import app.openhikes.core.common.DefaultDispatcher
import app.openhikes.core.common.IoDispatcher
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.storage.LibraryStorage
import app.openhikes.core.data.AndroidGpxFileSource
import app.openhikes.core.data.AndroidPhotoFileIo
import app.openhikes.core.data.AndroidStopPlaceSearchSource
import app.openhikes.core.data.AndroidWeatherAlertNotifier
import app.openhikes.core.data.AndroidWeatherPlaceNameSource
import app.openhikes.core.data.ArchiveTrailGraphProvider
import app.openhikes.core.data.AssetBundledGpxFixtureSource
import app.openhikes.core.data.AssetBundledTrailGraphFixtureSource
import app.openhikes.core.data.BundledGpxFixtureSource
import app.openhikes.core.data.BundledTrailGraphFixtureSource
import app.openhikes.core.data.CommonsPhotoRefetchRepository
import app.openhikes.core.data.CommonsPhotosConsent
import app.openhikes.core.data.DataStoreArmedTrailStore
import app.openhikes.core.data.DataStoreMapViewpointRepository
import app.openhikes.core.data.DefaultCommonsPhotoRefetchRepository
import app.openhikes.core.data.DefaultFirstRunTipsRepository
import app.openhikes.core.data.DefaultHikeCommonsPhotoSearch
import app.openhikes.core.data.DefaultHikeLinkRepository
import app.openhikes.core.data.DefaultOfflineCountryRepository
import app.openhikes.core.data.DefaultPhotoShareRepository
import app.openhikes.core.data.DefaultReliefSquaresSource
import app.openhikes.core.data.DefaultSharedHikeRepository
import app.openhikes.core.data.DefaultWeatherRepository
import app.openhikes.core.data.DiskStagedPlacePhotoStore
import app.openhikes.core.data.DownloadedElevationSquares
import app.openhikes.core.data.DownloadedTrailCells
import app.openhikes.core.data.DurableLibraryHikeRepository
import app.openhikes.core.data.FileKeptTileStore
import app.openhikes.core.data.FileWeatherReadingStore
import app.openhikes.core.data.FileWidgetSnapshotStore
import app.openhikes.core.data.FirstRunTipsRepository
import app.openhikes.core.data.GpxFileSource
import app.openhikes.core.data.HealthConnectHikeExport
import app.openhikes.core.data.HikeCommonsPhotoSearch
import app.openhikes.core.data.HikeHealthExport
import app.openhikes.core.data.HikeLinkRepository
import app.openhikes.core.data.HikePhotoStore
import app.openhikes.core.data.HikeRepository
import app.openhikes.core.data.KeptLibraryLines
import app.openhikes.core.data.KeptTileStore
import app.openhikes.core.data.LaunchAwareCommonsPhotoRefetchSource
import app.openhikes.core.data.LaunchAwareCommonsPhotoSource
import app.openhikes.core.data.LaunchAwareCuratedTrailSource
import app.openhikes.core.data.LaunchAwareMapPlaceSearchSource
import app.openhikes.core.data.LaunchAwareRouteElevationSource
import app.openhikes.core.data.LaunchAwareWeatherReadingSource
import app.openhikes.core.data.LibraryHikePhotoStore
import app.openhikes.core.data.LocalTrailStopGround
import app.openhikes.core.data.MapViewpointRepository
import app.openhikes.core.data.MediaStorePhotoLibraryMirror
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.data.OfflineCountryDownloadScheduler
import app.openhikes.core.data.OfflineCountryElevationSquares
import app.openhikes.core.data.OfflineCountryPlaceSquares
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.OfflineCountryTrailCells
import app.openhikes.core.data.OfflineCountryTrailGraphSquares
import app.openhikes.core.data.OfflineFirstTrailDraftRepository
import app.openhikes.core.data.OfflineFirstUserSettingsRepository
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.data.OfflineTrailGraphCoverage
import app.openhikes.core.data.OsmTrailLegRouter
import app.openhikes.core.data.PhotoFileIo
import app.openhikes.core.data.PhotoLibraryMirror
import app.openhikes.core.data.PhotoShareRepository
import app.openhikes.core.data.ReliefSquaresSource
import app.openhikes.core.data.ShareCacheSweepScheduler
import app.openhikes.core.data.SharedHikeRepository
import app.openhikes.core.data.StagedPlacePhotoStore
import app.openhikes.core.data.StopPlaceSearchSource
import app.openhikes.core.data.StoredCommonsPhotosConsent
import app.openhikes.core.data.TrailDraftRepository
import app.openhikes.core.data.TrailGraphCoverage
import app.openhikes.core.data.TrailGraphRouteStretchRouter
import app.openhikes.core.data.TrailStopGround
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.data.WeatherAlertNotifier
import app.openhikes.core.data.WeatherReadingStore
import app.openhikes.core.data.WeatherRepository
import app.openhikes.core.data.WidgetSnapshotStore
import app.openhikes.core.data.WorkManagerOfflineCountryDownloadScheduler
import app.openhikes.core.data.WorkManagerShareCacheSweepScheduler
import app.openhikes.core.model.ArmedTrailStore
import app.openhikes.core.model.CommonsPhotoRefetchSource
import app.openhikes.core.model.CommonsPhotoSource
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.RouteElevationSource
import app.openhikes.core.model.RouteStretchRouter
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegRouter
import app.openhikes.core.model.WeatherPlaceNameSource
import app.openhikes.core.model.WeatherReadingSource
import app.openhikes.core.network.DownloadedPlaceSquares
import app.openhikes.core.network.DownloadedTrailGraphSquares
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.util.UUID
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * Hilt bindings for `:core:data` repositories, GPX IO, and offline country archive storage.
 */
@Module
@InstallIn(SingletonComponent::class)
@Suppress("TooManyFunctions")
abstract class DataModule {
    @Binds
    @Singleton
    internal abstract fun bindUserSettingsRepository(impl: OfflineFirstUserSettingsRepository): UserSettingsRepository

    @Binds
    internal abstract fun bindCommonsPhotosConsent(impl: StoredCommonsPhotosConsent): CommonsPhotosConsent

    @Binds
    @Singleton
    internal abstract fun bindHikeRepository(impl: DurableLibraryHikeRepository): HikeRepository

    @Binds
    @Singleton
    internal abstract fun bindHikeLinkRepository(impl: DefaultHikeLinkRepository): HikeLinkRepository

    @Binds
    @Singleton
    internal abstract fun bindSharedHikeRepository(impl: DefaultSharedHikeRepository): SharedHikeRepository

    @Binds
    @Singleton
    internal abstract fun bindPhotoShareRepository(impl: DefaultPhotoShareRepository): PhotoShareRepository

    @Binds
    @Singleton
    internal abstract fun bindShareCacheSweepScheduler(
        impl: WorkManagerShareCacheSweepScheduler
    ): ShareCacheSweepScheduler

    @Binds
    @Singleton
    internal abstract fun bindHikeHealthExport(impl: HealthConnectHikeExport): HikeHealthExport

    @Binds
    @Singleton
    internal abstract fun bindGpxFileSource(impl: AndroidGpxFileSource): GpxFileSource

    @Binds
    @Singleton
    internal abstract fun bindBundledGpxFixtureSource(impl: AssetBundledGpxFixtureSource): BundledGpxFixtureSource

    @Binds
    @Singleton
    internal abstract fun bindOfflineCountryRepository(impl: DefaultOfflineCountryRepository): OfflineCountryRepository

    @Binds
    @Singleton
    internal abstract fun bindOfflineTileArchiveSource(impl: OfflineCountryArchives): OfflineTileArchiveSource

    @Binds
    @Singleton
    internal abstract fun bindDownloadedElevationSquares(
        impl: OfflineCountryElevationSquares
    ): DownloadedElevationSquares

    @Binds
    @Singleton
    internal abstract fun bindDownloadedTrailCells(impl: OfflineCountryTrailCells): DownloadedTrailCells

    @Binds
    @Singleton
    internal abstract fun bindDownloadedTrailGraphSquares(
        impl: OfflineCountryTrailGraphSquares
    ): DownloadedTrailGraphSquares

    @Binds
    @Singleton
    internal abstract fun bindDownloadedPlaceSquares(impl: OfflineCountryPlaceSquares): DownloadedPlaceSquares

    @Binds
    @Singleton
    internal abstract fun bindCommonsPhotoRefetchSource(
        impl: LaunchAwareCommonsPhotoRefetchSource
    ): CommonsPhotoRefetchSource

    @Binds
    internal abstract fun bindCommonsPhotoRefetchRepository(
        impl: DefaultCommonsPhotoRefetchRepository
    ): CommonsPhotoRefetchRepository

    @Binds
    internal abstract fun bindHikeCommonsPhotoSearch(impl: DefaultHikeCommonsPhotoSearch): HikeCommonsPhotoSearch

    @Binds
    @Singleton
    internal abstract fun bindRouteElevationSource(impl: LaunchAwareRouteElevationSource): RouteElevationSource

    @Binds
    @Singleton
    internal abstract fun bindReliefSquaresSource(impl: DefaultReliefSquaresSource): ReliefSquaresSource

    @Binds
    @Singleton
    internal abstract fun bindOfflineCountryDownloadScheduler(
        impl: WorkManagerOfflineCountryDownloadScheduler
    ): OfflineCountryDownloadScheduler

    @Binds
    @Singleton
    internal abstract fun bindRouteStretchRouter(impl: TrailGraphRouteStretchRouter): RouteStretchRouter

    @Binds
    @Singleton
    internal abstract fun bindTrailDraftRepository(impl: OfflineFirstTrailDraftRepository): TrailDraftRepository

    @Binds
    @Singleton
    internal abstract fun bindStopPlaceSearchSource(impl: AndroidStopPlaceSearchSource): StopPlaceSearchSource

    @Binds
    @Singleton
    internal abstract fun bindTrailStopGround(impl: LocalTrailStopGround): TrailStopGround

    @Binds
    @Singleton
    internal abstract fun bindBundledTrailGraphFixtureSource(
        impl: AssetBundledTrailGraphFixtureSource
    ): BundledTrailGraphFixtureSource

    @Binds
    @Singleton
    internal abstract fun bindTrailGraphProvider(impl: ArchiveTrailGraphProvider): TrailGraphProvider

    @Binds
    @Singleton
    internal abstract fun bindTrailLegRouter(impl: OsmTrailLegRouter): TrailLegRouter

    @Binds
    @Singleton
    internal abstract fun bindTrailGraphCoverage(impl: OfflineTrailGraphCoverage): TrailGraphCoverage
}

/** On its own, so a journey can put community trails it answers for itself in this one's place. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CuratedTrailSourceModule {
    @Binds
    @Singleton
    internal abstract fun bindCuratedTrailSource(impl: LaunchAwareCuratedTrailSource): CuratedTrailSource
}

/** On its own, so a journey can put Wikimedia Commons photos it lets arrive itself in this one's place. */
@Module
@InstallIn(SingletonComponent::class)
abstract class CommonsPhotoSourceModule {
    @Binds
    @Singleton
    internal abstract fun bindCommonsPhotoSource(impl: LaunchAwareCommonsPhotoSource): CommonsPhotoSource
}

/** On its own, so a journey can put a place search it answers itself in this one's place. */
@Module
@InstallIn(SingletonComponent::class)
abstract class MapPlaceSearchModule {
    @Binds
    @Singleton
    internal abstract fun bindMapPlaceSearchSource(impl: LaunchAwareMapPlaceSearchSource): MapPlaceSearchSource
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PhotoDataModule {
    @Binds
    @Singleton
    internal abstract fun bindPhotoLibraryMirror(impl: MediaStorePhotoLibraryMirror): PhotoLibraryMirror

    @Binds
    @Singleton
    internal abstract fun bindPhotoFileIo(impl: AndroidPhotoFileIo): PhotoFileIo
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WeatherDataModule {
    @Binds
    @Singleton
    internal abstract fun bindWeatherReadingSource(impl: LaunchAwareWeatherReadingSource): WeatherReadingSource

    @Binds
    @Singleton
    internal abstract fun bindWeatherPlaceNameSource(impl: AndroidWeatherPlaceNameSource): WeatherPlaceNameSource

    @Binds
    @Singleton
    internal abstract fun bindWeatherAlertNotifier(impl: AndroidWeatherAlertNotifier): WeatherAlertNotifier

    @Binds
    @Singleton
    internal abstract fun bindWeatherRepository(impl: DefaultWeatherRepository): WeatherRepository
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TipsDataModule {
    @Binds
    @Singleton
    internal abstract fun bindFirstRunTipsRepository(impl: DefaultFirstRunTipsRepository): FirstRunTipsRepository

    @Binds
    @Singleton
    internal abstract fun bindMapViewpointRepository(impl: DataStoreMapViewpointRepository): MapViewpointRepository

    @Binds
    @Singleton
    internal abstract fun bindArmedTrailStore(impl: DataStoreArmedTrailStore): ArmedTrailStore
}

@Module
@InstallIn(SingletonComponent::class)
object OfflineStoreProvidesModule {
    @Provides
    @Singleton
    fun provideOfflineCountryStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder
    ): OfflineCountryStore {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.offlineCountriesScenarioName != null) {
            File(context.cacheDir, "ui_test_offline_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, OfflineCountryStore.DIRECTORY_NAME)
        }
        return OfflineCountryStore(directory)
    }

    /**
     * The tiles *Auto-Save Tiles* keeps, in `noBackupFilesDir`. A UI test with an in-memory library
     * gets a folder of its own, as its photos do, so no run sees another's tiles.
     */
    @Provides
    @Singleton
    fun provideKeptTileStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): KeptTileStore {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.useInMemoryDatabase) {
            File(context.cacheDir, "ui_test_kept_tiles_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, FileKeptTileStore.DIRECTORY_NAME)
        }
        return FileKeptTileStore(root = directory, ioDispatcher = ioDispatcher)
    }

    /** A UI test with an in-memory library gets a folder of its own, as its kept tiles do. */
    @Provides
    @Singleton
    internal fun provideKeptLibraryLines(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        libraryStorage: LibraryStorage,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): KeptLibraryLines {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.useInMemoryDatabase) {
            File(context.cacheDir, "ui_test_library_lines_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, KeptLibraryLines.DIRECTORY_NAME)
        }
        return KeptLibraryLines(directory, libraryStorage, ioDispatcher)
    }

    @Provides
    @Singleton
    fun provideHikePhotoStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        libraryStorage: LibraryStorage,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ): HikePhotoStore {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.useInMemoryDatabase) {
            File(context.cacheDir, "ui_test_photos_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, HikePhotoStore.DIRECTORY_NAME)
        }
        return LibraryHikePhotoStore(
            libraryStorage = libraryStorage,
            durableDirectory = directory,
            temporaryDirectory = File(context.cacheDir, LibraryHikePhotoStore.TEMPORARY_DIRECTORY_NAME),
            ioDispatcher = ioDispatcher,
            defaultDispatcher = defaultDispatcher
        )
    }

    @Provides
    @Singleton
    fun provideStagedPlacePhotoStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        photoFileIo: PhotoFileIo,
        @ApplicationScope applicationScope: CoroutineScope,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
        @DefaultDispatcher defaultDispatcher: CoroutineDispatcher
    ): StagedPlacePhotoStore {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.useInMemoryDatabase) {
            File(context.cacheDir, "ui_test_staged_place_photos_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, StagedPlacePhotoStore.DIRECTORY_NAME)
        }
        return DiskStagedPlacePhotoStore(
            rootDir = directory,
            photoFileIo = photoFileIo,
            cleanupScope = applicationScope,
            ioDispatcher = ioDispatcher,
            defaultDispatcher = defaultDispatcher
        )
    }

    @Provides
    @Singleton
    fun provideWeatherReadingStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): WeatherReadingStore {
        val config = launchConfigHolder.current.value
        val file = if (config.isUiTesting && config.useIsolatedDataStore) {
            File(context.cacheDir, "ui_test_weather_${UUID.randomUUID()}.json")
        } else {
            File(context.noBackupFilesDir, FileWeatherReadingStore.FILE_NAME)
        }
        return FileWeatherReadingStore(
            file = file,
            launchConfigHolder = launchConfigHolder,
            ioDispatcher = ioDispatcher
        )
    }

    @Provides
    @Singleton
    fun provideWidgetSnapshotStore(
        @ApplicationContext context: Context,
        launchConfigHolder: LaunchConfigHolder,
        @IoDispatcher ioDispatcher: CoroutineDispatcher
    ): WidgetSnapshotStore {
        val config = launchConfigHolder.current.value
        val directory = if (config.isUiTesting && config.useIsolatedDataStore) {
            File(context.cacheDir, "ui_test_widget_${UUID.randomUUID()}")
        } else {
            File(context.noBackupFilesDir, FileWidgetSnapshotStore.DIRECTORY_NAME)
        }
        return FileWidgetSnapshotStore(
            rootDir = directory,
            ioDispatcher = ioDispatcher
        )
    }
}
