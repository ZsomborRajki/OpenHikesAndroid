package app.openhikes.core.data.di

import app.openhikes.core.data.AndroidLibraryArchiveFileIo
import app.openhikes.core.data.DefaultLibraryBackupRepository
import app.openhikes.core.data.LibraryArchiveFileIo
import app.openhikes.core.data.LibraryBackupRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt bindings for whole-library backup and restore.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class LibraryBackupDataModule {
    @Binds
    @Singleton
    internal abstract fun bindLibraryBackupRepository(impl: DefaultLibraryBackupRepository): LibraryBackupRepository

    @Binds
    @Singleton
    internal abstract fun bindLibraryArchiveFileIo(impl: AndroidLibraryArchiveFileIo): LibraryArchiveFileIo
}
